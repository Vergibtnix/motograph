package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vergibtnix.motograph.service.RoutingService.GeoPoint;
import com.vergibtnix.motograph.service.RoutingService.RoutingOptions;
import com.vergibtnix.motograph.service.RoutingService.RoutingResult;
import com.vergibtnix.motograph.service.RoutingService.Step;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * RoutingService gegen einen lokalen Fake-Server, der wie Valhalla bzw. OSRM antwortet.
 * So wird auch geprueft, was tatsaechlich an den Routing-Dienst geschickt wird.
 */
class RoutingServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<GeoPoint> START_END = List.of(new GeoPoint(47.0, 11.0), new GeoPoint(47.1, 11.0));

    private record Recorded(String method, String path, String body) {}

    private HttpServer server;
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String responseBody = "{}";

    private ElevationService elevationService;
    private RoutingService routingService;

    @BeforeEach
    void startFakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        elevationService = mock(ElevationService.class);
        routingService = new RoutingService(baseUrl + "/osrm", baseUrl + "/valhalla", elevationService);
    }

    @AfterEach
    void stopFakeServer() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().toString(), body));
        byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private JsonNode lastValhallaRequest() throws IOException {
        Recorded last = requests.get(requests.size() - 1);
        assertThat(last.path()).isEqualTo("/valhalla/route");
        assertThat(last.method()).isEqualTo("POST");
        return MAPPER.readTree(last.body());
    }

    // ---------- OSRM ----------

    @Test
    void withoutOptionsOsrmIsUsed() {
        responseBody = """
                {"code":"Ok","routes":[{"distance":12500,"duration":900,
                  "geometry":{"coordinates":[[11.0,47.0],[11.0,47.05],[11.0,47.1]]},
                  "legs":[{"steps":[
                    {"maneuver":{"type":"depart","modifier":"straight","location":[11.0,47.0]},"name":"Dorfstrasse","ref":""},
                    {"maneuver":{"type":"turn","modifier":"left","location":[11.0,47.05]},"name":"","ref":"B2"},
                    {"maneuver":{"type":"arrive","location":[11.0,47.1]},"name":"","ref":""}]}]}]}
                """;

        RoutingResult result = routingService.calculate(START_END, new RoutingOptions(false, false));

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).path()).startsWith("/osrm/route/v1/driving/11.0,47.0;11.0,47.1?");
        assertThat(result.distanceKm()).isEqualTo(12.5);
        assertThat(result.durationMin()).isEqualTo(15.0);
        assertThat(result.geometry()).hasSize(3);
        assertThat(result.hasMotorway()).isNull(); // OSRM weiss das nicht
        assertThat(result.steps()).extracting(Step::sign).containsExactly("depart", "left", "arrive");
        assertThat(result.steps().get(1).instruction()).isEqualTo("Links abbiegen auf B2");
    }

    @Test
    void osrmMotorwayExitCarriesNumberSignAndLanes() {
        responseBody = """
                {"code":"Ok","routes":[{"distance":12500,"duration":900,
                  "geometry":{"coordinates":[[11.0,47.0],[11.0,47.05],[11.0,47.1]]},
                  "legs":[{"steps":[
                    {"maneuver":{"type":"depart","modifier":"straight","location":[11.0,47.0]},"name":"","ref":"A 9"},
                    {"maneuver":{"type":"off ramp","modifier":"slight right","location":[11.0,47.05]},"name":"","ref":"",
                     "exits":"67","destinations":"B 13: Garching, Eching",
                     "intersections":[{"lanes":[
                       {"indications":["straight"],"valid":false},
                       {"indications":["straight"],"valid":false},
                       {"indications":["slight right"],"valid":true}]}]},
                    {"maneuver":{"type":"arrive","location":[11.0,47.1]},"name":"","ref":""}]}]}]}
                """;

        Step exit = routingService.calculate(START_END, new RoutingOptions(false, false)).steps().get(1);

        assertThat(exit.sign()).isEqualTo("slight-right");
        assertThat(exit.exitNumber()).isEqualTo("67");
        assertThat(exit.toward()).isEqualTo("B 13 · Garching, Eching");
        assertThat(exit.instruction()).isEqualTo("Ausfahrt 67 rechts nehmen Richtung Garching, Eching");
        assertThat(exit.lanes()).extracting(RoutingService.Lane::valid).containsExactly(false, false, true);
    }

    @Test
    void osrmErrorCodeIsReported() {
        responseBody = """
                {"code":"NoRoute","routes":[]}
                """;

        assertThatThrownBy(() -> routingService.calculate(START_END, new RoutingOptions(false, false)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NoRoute");
    }

    // ---------- Valhalla ----------

    @Test
    void avoidOptionsAreSentToValhallaAndResultIsParsed() throws IOException {
        List<List<Double>> line = List.of(List.of(11.0, 47.0), List.of(11.0, 47.05), List.of(11.01, 47.1));
        responseBody = valhallaResponse(trip(line, 12.3, 840, false, true, List.of(
                maneuver(1, "Losfahren", 0, "B2"),
                maneuver(10, "Rechts abbiegen auf Hauptstrasse", 1, "Hauptstrasse"),
                maneuver(4, "Sie haben Ihr Ziel erreicht", 2))));

        RoutingResult result = routingService.calculate(START_END, new RoutingOptions(true, true));

        JsonNode request = lastValhallaRequest();
        assertThat(request.path("costing").asText()).isEqualTo("motorcycle");
        assertThat(request.path("costing_options").path("motorcycle").path("use_highways").asDouble()).isZero();
        assertThat(request.path("costing_options").path("motorcycle").path("use_tolls").asDouble()).isZero();
        assertThat(request.has("alternates")).isFalse();
        assertThat(request.path("locations").get(1).path("lat").asDouble()).isEqualTo(47.1);

        assertThat(result.distanceKm()).isEqualTo(12.3);
        assertThat(result.durationMin()).isEqualTo(14.0);
        assertThat(result.hasMotorway()).isFalse();
        assertThat(result.hasToll()).isTrue();
        assertThat(result.geometry()).hasSize(3);
        assertThat(result.geometry().get(2).get(0)).isCloseTo(11.01, within(1e-6));
        assertThat(result.geometry().get(2).get(1)).isCloseTo(47.1, within(1e-6));
        assertThat(result.steps()).extracting(Step::sign).containsExactly("depart", "right", "arrive");
        assertThat(result.steps().get(1).road()).isEqualTo("Hauptstrasse");
    }

    @Test
    void valhallaExitSignIsParsed() {
        Map<String, Object> exitManeuver = Map.of("type", 20, "instruction", "Nehmen Sie die Ausfahrt 67.",
                "begin_shape_index", 1, "street_names", List.of(),
                "sign", Map.of(
                        "exit_number_elements", List.of(Map.of("text", "67")),
                        "exit_branch_elements", List.of(Map.of("text", "B 13")),
                        "exit_toward_elements", List.of(Map.of("text", "Garching"), Map.of("text", "Eching"))));
        responseBody = valhallaResponse(trip(straight(), 11, 700, true, false, List.of(
                maneuver(1, "Losfahren", 0, "A 9"), exitManeuver, maneuver(4, "Ziel", 100))));

        Step exit = routingService.calculate(START_END, new RoutingOptions(false, true)).steps().get(1);

        assertThat(exit.sign()).isEqualTo("slight-right");
        assertThat(exit.exitNumber()).isEqualTo("67");
        assertThat(exit.toward()).isEqualTo("B 13 · Garching, Eching");
    }

    @Test
    void onlyTollAvoidanceKeepsMotorwaysNeutral() throws IOException {
        responseBody = valhallaResponse(trip(straight(), 11, 700, false, false, List.of()));

        routingService.calculate(START_END, new RoutingOptions(false, true));

        JsonNode motorcycle = lastValhallaRequest().path("costing_options").path("motorcycle");
        assertThat(motorcycle.path("use_highways").asDouble()).isEqualTo(0.5);
        assertThat(motorcycle.path("use_tolls").asDouble()).isZero();
    }

    @Test
    void curvyPicksCurviestAlternativeAndAvoidsMotorways() throws IOException {
        responseBody = valhallaResponse(
                trip(straight(), 11, 20 * 60, true, false, List.of()),
                trip(zigzag(), 14, 25 * 60, false, false, List.of()));

        RoutingResult result = routingService.calculate(START_END, new RoutingOptions(false, false, true));

        JsonNode request = lastValhallaRequest();
        assertThat(request.path("alternates").asInt()).isEqualTo(2);
        assertThat(request.path("costing_options").path("motorcycle").path("use_highways").asDouble()).isZero();

        assertThat(result.distanceKm()).isEqualTo(14);
        assertThat(result.hasMotorway()).isFalse();
        assertThat(result.curviness()).isGreaterThan(100);
    }

    @Test
    void curvyIgnoresAlternativeThatTakesFarLonger() {
        responseBody = valhallaResponse(
                trip(straight(), 11, 20 * 60, false, false, List.of()),
                trip(zigzag(), 30, 40 * 60, false, false, List.of())); // doppelt so lange -> zu viel

        RoutingResult result = routingService.calculate(START_END, new RoutingOptions(false, false, true));

        assertThat(result.distanceKm()).isEqualTo(11);
        assertThat(result.curviness()).isLessThan(5);
    }

    @Test
    void curvyWithViaPointsRequestsNoAlternatives() throws IOException {
        responseBody = valhallaResponse(trip(straight(), 11, 700, false, false, List.of()));
        List<GeoPoint> withVia = List.of(new GeoPoint(47.0, 11.0), new GeoPoint(47.05, 11.0), new GeoPoint(47.1, 11.0));

        routingService.calculate(withVia, new RoutingOptions(false, false, true));

        assertThat(lastValhallaRequest().has("alternates")).isFalse();
    }

    @Test
    void valhallaErrorMessageIsPassedOn() {
        status = 400;
        responseBody = """
                {"error_code":442,"error":"No path could be found for input","status_code":400}
                """;

        assertThatThrownBy(() -> routingService.calculate(START_END, new RoutingOptions(true, false)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No path could be found");
    }

    // ---------- Allgemein ----------

    @Test
    void atLeastStartAndEndAreRequired() {
        assertThatThrownBy(() -> routingService.calculate(List.of(new GeoPoint(47, 11)), new RoutingOptions(false, false)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(requests).isEmpty();
    }

    @Test
    void elevationIsAddedWhenAvailable() {
        responseBody = valhallaResponse(trip(straight(), 11, 700, false, false, List.of()));
        List<List<Double>> profile = List.of(List.of(0.0, 600.0), List.of(11.0, 1450.0));
        when(elevationService.profile(any())).thenReturn(new ElevationService.ElevationResult(870, 20, profile));

        RoutingResult result = routingService.calculate(START_END, new RoutingOptions(true, false));

        assertThat(result.elevationGain()).isEqualTo(870);
        assertThat(result.elevationLoss()).isEqualTo(20);
        assertThat(result.elevationProfile()).isEqualTo(profile);
    }

    @Test
    void missingElevationServiceStillReturnsRoute() {
        responseBody = valhallaResponse(trip(straight(), 11, 700, false, false, List.of()));
        when(elevationService.profile(any())).thenReturn(null);

        RoutingResult result = routingService.calculate(START_END, new RoutingOptions(true, false));

        assertThat(result.elevationGain()).isZero();
        assertThat(result.elevationProfile()).isEmpty();
        assertThat(result.distanceKm()).isEqualTo(11);
    }

    @Test
    void polylineDecodingMatchesEncoding() {
        List<List<Double>> line = zigzag();
        List<List<Double>> decoded = RoutingService.decodePolyline6(encodePolyline6(line));
        assertThat(decoded).hasSameSizeAs(line);
        for (int i = 0; i < line.size(); i++) {
            assertThat(decoded.get(i).get(0)).isCloseTo(line.get(i).get(0), within(1e-6));
            assertThat(decoded.get(i).get(1)).isCloseTo(line.get(i).get(1), within(1e-6));
        }
    }

    // ---------- Testdaten ----------

    /** ~11 km gerade nach Norden */
    private static List<List<Double>> straight() {
        List<List<Double>> line = new ArrayList<>();
        for (int i = 0; i <= 100; i++) line.add(List.of(11.0, 47.0 + 0.001 * i));
        return line;
    }

    /** Gleicher Weg nach Norden, aber in engen Schlangenlinien */
    private static List<List<Double>> zigzag() {
        List<List<Double>> line = new ArrayList<>();
        for (int i = 0; i <= 1000; i++) {
            double t = i / 1000.0;
            line.add(List.of(11.0 + 0.002 * Math.sin(t * 30 * 2 * Math.PI), 47.0 + 0.1 * t));
        }
        return line;
    }

    private static Map<String, Object> maneuver(int type, String instruction, int shapeIndex, String... streets) {
        return Map.of("type", type, "instruction", instruction, "begin_shape_index", shapeIndex, "street_names", List.of(streets));
    }

    private static Map<String, Object> trip(List<List<Double>> line, double km, double seconds,
                                            boolean highway, boolean toll, List<Map<String, Object>> maneuvers) {
        return Map.of(
                "legs", List.of(Map.of("shape", encodePolyline6(line), "maneuvers", maneuvers)),
                "summary", Map.of("length", km, "time", seconds, "has_highway", highway, "has_toll", toll));
    }

    @SafeVarargs
    private static String valhallaResponse(Map<String, Object> main, Map<String, Object>... alternates) {
        try {
            return MAPPER.writeValueAsString(Map.of(
                    "trip", main,
                    "alternates", List.of(alternates).stream().map(t -> Map.of("trip", t)).toList()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Gegenstueck zu RoutingService.decodePolyline6: [lng, lat] -> Polyline mit 6 Nachkommastellen */
    private static String encodePolyline6(List<List<Double>> line) {
        StringBuilder out = new StringBuilder();
        long lastLat = 0;
        long lastLng = 0;
        for (List<Double> point : line) {
            long lat = Math.round(point.get(1) * 1e6);
            long lng = Math.round(point.get(0) * 1e6);
            encodeValue(lat - lastLat, out);
            encodeValue(lng - lastLng, out);
            lastLat = lat;
            lastLng = lng;
        }
        return out.toString();
    }

    private static void encodeValue(long value, StringBuilder out) {
        long v = value < 0 ? ~(value << 1) : value << 1;
        while (v >= 0x20) {
            out.append((char) ((0x20 | (v & 0x1f)) + 63));
            v >>= 5;
        }
        out.append((char) (v + 63));
    }
}
