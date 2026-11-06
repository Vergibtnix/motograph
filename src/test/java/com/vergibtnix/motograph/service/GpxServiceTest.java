package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.model.Route;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GpxServiceTest {

    private final ElevationService elevation = mock(ElevationService.class);
    private final GpxService service = new GpxService(elevation);
    private final ObjectMapper mapper = new ObjectMapper();

    private static byte[] gpx(String body) {
        return ("<?xml version=\"1.0\"?><gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\">" + body + "</gpx>")
                .getBytes(StandardCharsets.UTF_8);
    }

    /** Gerade nach Osten, alle ~111 m ein Punkt, mit steigender Hoehe */
    private static String track(int points, boolean withEle) {
        StringBuilder sb = new StringBuilder("<trk><name>Testrunde</name><trkseg>");
        for (int i = 0; i < points; i++) {
            sb.append("<trkpt lat=\"47.0\" lon=\"").append(11.0 + i * 0.00147).append("\">");
            if (withEle) sb.append("<ele>").append(500 + i).append("</ele>");
            sb.append("</trkpt>");
        }
        return sb.append("</trkseg></trk>").toString();
    }

    @Test
    void importsTrackWithElevationFromFile() throws Exception {
        GpxService.GpxDraft draft = service.importGpx(gpx(track(300, true)), "datei.gpx");

        assertThat(draft.name()).isEqualTo("Testrunde");
        assertThat(draft.distanceKm()).isCloseTo(33.2, within(0.5));
        assertThat(draft.elevationFromFile()).isTrue();
        assertThat(draft.elevationGain()).isCloseTo(299, within(5.0));
        // Gerade Linie: Douglas-Peucker laesst nur Anfang und Ende uebrig
        List<?> geometry = mapper.readValue(draft.geometryJson(), List.class);
        assertThat(geometry).hasSize(2);
        // Start, 8 Zwischenpunkte, Ziel
        List<Map<String, Object>> stops = mapper.readValue(draft.waypointsJson(), List.class);
        assertThat(stops).hasSize(10);
        assertThat(stops.get(0).get("label")).isEqualTo("Start");
        assertThat(stops.get(9).get("label")).isEqualTo("Ziel");
        assertThat(draft.durationMin()).isPositive();
        verifyNoInteractions(elevation);
    }

    @Test
    void withoutElevationAsksElevationService() {
        when(elevation.profile(anyList())).thenReturn(new ElevationService.ElevationResult(120, 80, List.of(List.of(0.0, 500.0))));
        GpxService.GpxDraft draft = service.importGpx(gpx(track(50, false)), "meine_tour.gpx");

        assertThat(draft.elevationFromFile()).isFalse();
        assertThat(draft.elevationGain()).isEqualTo(120);
        verify(elevation).profile(anyList());
    }

    @Test
    void sparseRouteOnlyNeedsRouting() throws Exception {
        String rte = "<rte><name>Paesse</name>"
                + "<rtept lat=\"47.1\" lon=\"11.1\"><name>Garmisch</name></rtept>"
                + "<rtept lat=\"47.2\" lon=\"11.3\"><name>Innsbruck</name></rtept>"
                + "<rtept lat=\"46.9\" lon=\"11.0\"><name>Timmelsjoch</name></rtept></rte>";
        GpxService.GpxDraft draft = service.importGpx(gpx(rte), null);

        assertThat(draft.geometryJson()).isNull();
        List<Map<String, Object>> stops = mapper.readValue(draft.waypointsJson(), List.class);
        assertThat(stops).extracting(s -> s.get("label")).containsExactly("Garmisch", "Innsbruck", "Timmelsjoch");
    }

    @Test
    void namedRoutePointsBecomeStopsWhenTheyMatchTheTrack() throws Exception {
        String rte = "<rte><rtept lat=\"47.0\" lon=\"11.0\"><name>Los</name></rtept>"
                + "<rtept lat=\"47.0\" lon=\"11.4381\"><name>Ende</name></rtept></rte>";
        GpxService.GpxDraft draft = service.importGpx(gpx(rte + track(300, true)), null);

        List<Map<String, Object>> stops = mapper.readValue(draft.waypointsJson(), List.class);
        assertThat(stops).extracting(s -> s.get("label")).containsExactly("Los", "Ende");
    }

    @Test
    void rejectsGarbageAndXxe() {
        assertThatThrownBy(() -> service.importGpx("kein xml".getBytes(), null)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.importGpx("<kml></kml>".getBytes(), null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("keine GPX");
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE gpx [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><gpx>&x;</gpx>";
        assertThatThrownBy(() -> service.importGpx(xxe.getBytes(), null)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.importGpx(gpx("<trk><trkseg><trkpt lat=\"1\" lon=\"1\"/></trkseg></trk>"), null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("keine Strecke");
    }

    @Test
    void exportWritesWaypointsAndTrackWithElevation() {
        Route route = new Route("Tegernsee & mehr <3>", 10, 100, null);
        route.setWaypointsJson("[{\"label\":\"Gmund, Miesbach, Bayern\",\"lat\":47.75,\"lng\":11.73},{\"label\":\"Ziel\",\"lat\":47.7,\"lng\":11.8}]");
        route.setGeometryJson("[[11.73,47.75],[11.76,47.72],[11.8,47.7]]");
        route.setElevationProfileJson("[[0,700],[3,800],[7,750]]");

        String gpx = service.export(route);

        assertThat(gpx).contains("<name>Tegernsee &amp; mehr &lt;3&gt;</name>")
                .contains("<wpt lat=\"47.750000\" lon=\"11.730000\"><name>Gmund, Miesbach</name></wpt>")
                .contains("<trkpt lat=\"47.750000\" lon=\"11.730000\"><ele>700</ele></trkpt>")
                .contains("</trkseg>");
        // und wieder einlesbar
        GpxService.GpxDraft back = service.importGpx(gpx.getBytes(StandardCharsets.UTF_8), null);
        assertThat(back.name()).isEqualTo("Tegernsee & mehr <3>");
        assertThat(back.distanceKm()).isCloseTo(route.getDistanceKm(), within(5.0));
    }

    @Test
    void fileNameIsAsciiSafe() {
        assertThat(GpxService.fileName(new Route("Große Pässe-Runde: Süd/Tirol!", 1, 1, null)))
                .isEqualTo("Grosse_Paesse-Runde_Sued_Tirol.gpx");
        assertThat(GpxService.fileName(new Route("", 1, 1, null))).isEqualTo("motograph-tour.gpx");
    }

    @Test
    void simplifyKeepsCorners() {
        List<GpxService.Point> corner = List.of(
                new GpxService.Point(47.0, 11.0, Double.NaN, null),
                new GpxService.Point(47.0, 11.01, Double.NaN, null),
                new GpxService.Point(47.0, 11.02, Double.NaN, null),
                new GpxService.Point(47.01, 11.02, Double.NaN, null),
                new GpxService.Point(47.02, 11.02, Double.NaN, null));
        assertThat(GpxService.simplify(corner, 0.005)).hasSize(3);
    }
}
