package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Wettervorhersage fuer Punkte entlang einer Route zur jeweiligen Ankunftszeit.
 * Quelle: Open-Meteo (frei, ohne API-Key, max. 16 Tage voraus).
 */
@Service
public class WeatherService {

    /** time = geplante Ankunft (Unix-Sekunden) */
    public record WeatherQuery(double lat, double lng, long time) {}

    /**
     * available = false, wenn die Zeit ausserhalb des Vorhersagezeitraums liegt (dann sind alle Werte null).
     * weatherCode = WMO-Code, windSpeed/windGusts in km/h, precipitation in mm/h.
     */
    public record WeatherPoint(double lat, double lng, long time, boolean available,
                               Double temperature, Integer precipitationProbability, Double precipitation,
                               Integer weatherCode, Double windSpeed, Double windGusts) {

        static WeatherPoint unavailable(WeatherQuery q) {
            return new WeatherPoint(q.lat(), q.lng(), q.time(), false, null, null, null, null, null, null);
        }
    }

    public static final int MAX_POINTS = 30;
    private static final int FORECAST_DAYS = 16;
    private static final String HOURLY = "temperature_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m";

    private final String baseUrl;
    private final RestClient restClient;
    private final ObjectMapper mapper = new ObjectMapper();

    public WeatherService(@Value("${motograph.weather.url:https://api.open-meteo.com/v1/forecast}") String baseUrl) {
        this.baseUrl = baseUrl;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(15000);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public List<WeatherPoint> forecast(List<WeatherQuery> queries) {
        if (queries == null || queries.isEmpty()) return List.of();
        if (queries.size() > MAX_POINTS) {
            throw new IllegalArgumentException("Hoechstens " + MAX_POINTS + " Punkte auf einmal.");
        }

        // Vorhersage reicht von heute 00:00 UTC bis 16 Tage voraus
        Instant first = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant last = first.plus(FORECAST_DAYS, ChronoUnit.DAYS);
        List<WeatherQuery> inRange = queries.stream()
                .filter(q -> !Instant.ofEpochSecond(q.time()).isBefore(first) && Instant.ofEpochSecond(q.time()).isBefore(last))
                .toList();
        if (inRange.isEmpty()) {
            return queries.stream().map(WeatherPoint::unavailable).toList();
        }

        long latest = inRange.stream().mapToLong(WeatherQuery::time).max().orElseThrow();
        int days = (int) Math.min(FORECAST_DAYS,
                Duration.between(first, Instant.ofEpochSecond(latest)).toDays() + 1);

        String url = baseUrl
                + "?latitude=" + inRange.stream().map(q -> coord(q.lat())).collect(Collectors.joining(","))
                + "&longitude=" + inRange.stream().map(q -> coord(q.lng())).collect(Collectors.joining(","))
                + "&hourly=" + HOURLY
                + "&timeformat=unixtime&timezone=GMT&wind_speed_unit=kmh"
                + "&forecast_days=" + days;

        JsonNode root;
        try {
            root = mapper.readTree(restClient.get().uri(url).retrieve().body(String.class));
        } catch (Exception e) {
            throw new IllegalStateException("Wetterdienst nicht erreichbar: " + e.getMessage(), e);
        }

        // Ein Ort -> Objekt, mehrere Orte -> Array in derselben Reihenfolge
        List<JsonNode> locations = new ArrayList<>();
        if (root.isArray()) root.forEach(locations::add);
        else locations.add(root);

        List<WeatherPoint> result = new ArrayList<>();
        int index = 0;
        for (WeatherQuery query : queries) {
            if (!inRange.contains(query) || index >= locations.size()) {
                result.add(WeatherPoint.unavailable(query));
                continue;
            }
            // inRange behaelt die Reihenfolge, daher passt der naechste Eintrag
            result.add(pick(query, locations.get(index++).path("hourly")));
        }
        return result;
    }

    /** Stunde, die der Ankunftszeit am naechsten liegt */
    private static WeatherPoint pick(WeatherQuery query, JsonNode hourly) {
        JsonNode times = hourly.path("time");
        int best = -1;
        long bestDiff = Long.MAX_VALUE;
        for (int i = 0; i < times.size(); i++) {
            long diff = Math.abs(times.get(i).asLong() - query.time());
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        if (best < 0 || bestDiff > 3600) return WeatherPoint.unavailable(query);

        return new WeatherPoint(query.lat(), query.lng(), query.time(), true,
                number(hourly, "temperature_2m", best),
                integer(hourly, "precipitation_probability", best),
                number(hourly, "precipitation", best),
                integer(hourly, "weather_code", best),
                number(hourly, "wind_speed_10m", best),
                number(hourly, "wind_gusts_10m", best));
    }

    private static Double number(JsonNode hourly, String field, int index) {
        JsonNode value = hourly.path(field).path(index);
        return value.isNumber() ? value.asDouble() : null;
    }

    private static Integer integer(JsonNode hourly, String field, int index) {
        JsonNode value = hourly.path(field).path(index);
        return value.isNumber() ? value.asInt() : null;
    }

    private static String coord(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }
}
