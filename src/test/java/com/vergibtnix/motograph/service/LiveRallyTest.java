package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.RideParticipantRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Sammelpunkt (ETA) und Vorschlag fuer einen sicheren Halt */
class LiveRallyTest {

    private static final long NOW = 1_000_000_000L;

    private static LiveRideService.Rider rider(long id, double lat, double lng, Double km, Double speed) {
        LiveRideService.Rider r = new LiveRideService.Rider(id, "fahrer" + id);
        r.lat = lat;
        r.lng = lng;
        r.km = km;
        r.offKm = km == null ? null : 0.05;
        r.speedKmh = speed;
        r.connections = 1;
        r.updatedAt = NOW - 1000;
        return r;
    }

    @Test
    void etaAlongTheRouteUsesRouteKilometers() {
        // Sammelpunkt bei km 40 auf der Route, Fahrer bei km 20 mit 60 km/h -> 20 km -> 20 min
        LiveRideService.Rally rally = new LiveRideService.Rally(47.1, 11.1, "Tanke", "guide", NOW, 40.0, 0.1);
        var views = LiveRideService.evaluate(List.of(rider(1, 47.0, 11.0, 20.0, 60.0)), true, NOW, rally);

        assertThat(views.get(0).rallyKm()).isEqualTo(20.0);
        assertThat(views.get(0).etaMin()).isEqualTo(20.0);
    }

    @Test
    void etaOffRouteUsesDetourAndAssumedSpeedWhenStanding() {
        LiveRideService.Rally rally = new LiveRideService.Rally(47.0, 11.1, "Hier", "guide", NOW, null, null);
        var view = LiveRideService.evaluate(List.of(rider(1, 47.0, 11.0, null, 0.0)), false, NOW, rally).get(0);

        // ~7,6 km Luftlinie * 1,3 bei angenommenen 50 km/h
        assertThat(view.rallyKm()).isBetween(9.5, 10.3);
        assertThat(view.etaMin()).isBetween(11.0, 13.0);
    }

    @Test
    void arrivedRiderHasZeroEta() {
        assertThat(LiveRideService.etaMinutes(0.1, 0.0)).isZero();
        assertThat(LiveRideService.etaMinutes(0.5, 0.0)).isEqualTo(1.0);
    }

    @Test
    void suggestionIsFirstSafeStopAheadOfLeader() {
        List<PoiService.Poi> pois = List.of(
                new PoiService.Poi("fuel", "Zu nah", 47, 11, 30.5, null),
                new PoiService.Poi("pass", "Pass", 47, 11, 33.0, null),
                new PoiService.Poi("rest_area", "Parkplatz", 47, 11, 36.0, null),
                new PoiService.Poi("fuel", "Weiter", 47, 11, 40.0, null),
                new PoiService.Poi("fuel", "Zu weit", 47, 11, 80.0, null));

        LiveRideService.SuggestionView suggestion = LiveRideService.pickAhead(pois, 30.0);
        assertThat(suggestion.name()).isEqualTo("Parkplatz");
        assertThat(suggestion.aheadKm()).isEqualTo(6.0);

        assertThat(LiveRideService.pickAhead(pois, 79.5)).isNull();
    }

    @Test
    void nearestSafeStopWithoutRoute() {
        List<PoiService.Poi> pois = List.of(
                new PoiService.Poi("fuel", "Fern", 47.2, 11.0, null, null),
                new PoiService.Poi("services", "Nah", 47.01, 11.0, null, null));
        assertThat(LiveRideService.pickNearest(pois, 47.0, 11.0).name()).isEqualTo("Nah");
    }

    @Test
    void onlyOrganizerMaySetRally() {
        RideRepository rides = mock(RideRepository.class);
        Ride ride = new Ride();
        User organizer = new User("guide", null, null);
        ReflectionTestUtils.setField(organizer, "id", 7L);
        ride.setOrganizer(organizer);
        when(rides.findById(1L)).thenReturn(Optional.of(ride));
        LiveRideService service = new LiveRideService(rides, mock(RideParticipantRepository.class), mock(PoiService.class), mock(PushService.class));

        WebSocketSession session = mock(WebSocketSession.class);
        service.join(1L, session, 7L, "guide");
        service.join(1L, mock(WebSocketSession.class), 8L, "mitfahrer");

        assertThat(service.setRally(1L, 8L, 47.0, 11.0, "Ich nicht")).isFalse();
        assertThat(service.setRally(1L, 7L, 47.0, 11.0, "  Tankstelle   Gmund ")).isTrue();
        assertThat(service.clearRally(1L, 8L)).isFalse();
        assertThat(service.clearRally(1L, 7L)).isTrue();
        assertThat(service.setRally(1L, 7L, Double.NaN, 11.0, "x")).isFalse();
    }
}
