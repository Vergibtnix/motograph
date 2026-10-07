package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class RoutingService {

    public record GeoPoint(double lat, double lng) {}

    /** geometry = GeoJSON-Koordinaten [lng, lat] */
    public record RoutingResult(double distanceKm, double durationMin, List<List<Double>> geometry) {}

    private static final String BASE_URL = "https://router.project-osrm.org/route/v1/driving/";

    private final RestClient restClient = RestClient.create();
    private final ObjectMapper mapper = new ObjectMapper();

    public RoutingResult calculate(List<GeoPoint> points) {
        if (points == null || points.size() < 2) {
            throw new IllegalArgumentException("Mindestens Start und Ziel werden benoetigt.");
        }

        String coords = points.stream()
                .map(p -> p.lng() + "," + p.lat())
                .collect(Collectors.joining(";"));

        // Als reinen Text holen, damit kein JSON-Converter von Spring beteiligt ist
        String body = restClient.get()
                .uri(BASE_URL + coords + "?overview=full&geometries=geojson")
                .retrieve()
                .body(String.class);

        if (body == null || body.isBlank()) {
            throw new IllegalStateException("Leere Antwort vom Routing-Dienst.");
        }

        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (Exception e) {
            throw new IllegalStateException("Antwort des Routing-Dienstes nicht lesbar: " + e.getMessage(), e);
        }

        String code = root.path("code").asText();
        if (!"Ok".equals(code)) {
            throw new IllegalStateException("Keine Route gefunden (" + code + ").");
        }

        JsonNode routes = root.path("routes");
        if (!routes.isArray() || routes.size() == 0) {
            throw new IllegalStateException("Keine Route gefunden.");
        }

        JsonNode route = routes.get(0);
        double distanceKm = route.path("distance").asDouble() / 1000.0;
        double durationMin = route.path("duration").asDouble() / 60.0;

        List<List<Double>> line = new ArrayList<>();
        for (JsonNode c : route.path("geometry").path("coordinates")) {
            line.add(List.of(c.get(0).asDouble(), c.get(1).asDouble()));
        }

        return new RoutingResult(distanceKm, durationMin, line);
    }
}