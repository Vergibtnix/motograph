package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.util.GeoUtils;
import com.vergibtnix.motograph.util.OpeningHours;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tankstellen, Raststaetten und Rastplaetze aus OpenStreetMap (Overpass API).
 */
@Service
public class PoiService {

    /**
     * type: fuel, services (Raststaette) oder rest_area (Rastplatz); km = null ausserhalb einer Route.
     * brand = Marke (Aral, Shell ...), offKm = Luftlinie zur Route (null ausserhalb einer Route),
     * openingHours = Rohtext aus OSM, openNow = true/false/null (unbekannt),
     * fuels = Kraftstoffe ("Super E10", "Diesel" ...), features = Ausstattung ("Shop", "WC", "Luft" ...).
     */
    public record Poi(String type, String name, double lat, double lng, Double km, String brand, Double offKm,
                      String openingHours, Boolean openNow, List<String> fuels, List<String> features) {
        public Poi(String type, String name, double lat, double lng, Double km) {
            this(type, name, lat, lng, km, null, null, null, null, List.of(), List.of());
        }

        Poi along(double km, double offKm) {
            return new Poi(type, name, lat, lng, km, brand, offKm, openingHours, openNow, fuels, features);
        }
    }

    // Reihenfolge = Anzeige-Reihenfolge
    private static final Map<String, String> FUEL_TAGS = linked(
            "fuel:e10", "Super E10",
            "fuel:octane_95", "Super",
            "fuel:octane_98", "Super Plus",
            "fuel:octane_100", "Super 100",
            "fuel:diesel", "Diesel",
            "fuel:lpg", "LPG",
            "fuel:cng", "CNG");

    private static final Map<String, String> FEATURE_TAGS = linked(
            "toilets", "WC",
            "compressed_air", "Luft",
            "shop", "Shop",
            "car_wash", "Waschanlage");

    private static Map<String, String> linked(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }

    /** Oeffnungszeiten gelten in Ortszeit; Motograph faehrt im deutschsprachigen Raum */
    Clock clock = Clock.system(ZoneId.of("Europe/Berlin"));

    /** Groesste Strecke ohne Tankstelle: von km fromKm bis km toKm. */
    public record FuelGap(double fromKm, double toKm, double lengthKm) {}

    public record PoiResult(boolean available, List<Poi> pois, FuelGap longestFuelGap) {}

    private static final Logger log = LoggerFactory.getLogger(PoiService.class);

    // Hauptserver zuerst, dann Spiegel. Der Hauptserver ist oft nur kurz ausgelastet (502/504),
    // dann lohnt ein zweiter Versuch nach kurzer Pause - aber nur dann, nicht bei Timeouts.
    private static final List<String> ENDPOINTS = List.of(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://overpass.private.coffee/api/interpreter"
    );
    private static final long RETRY_PAUSE_MS = 1500;
    // Laenger soll niemand auf Tankstellen warten; danach "Erneut versuchen" anbieten
    private static final long TOTAL_BUDGET_MS = 20_000;
    // Waren gerade alle Server weg, nicht bei jeder Kartenbewegung wieder 20 s warten
    private static final long OUTAGE_PAUSE_MS = 30_000;
    private static final long CACHE_TTL_MS = 15 * 60_000;
    private static final int CACHE_SIZE = 200;
    private static final int FUEL_RADIUS_M = 1500;
    private static final int MAX_QUERY_POINTS = 150;
    private static final double MIN_SPACING_KM = 2.0;
    // Tankstellen und Raststaetten sind oft als Flaeche (way) erfasst, daher nwr + "out center"
    private static final String REST_AREAS = "^(services|rest_area)$";
    private static final double MAX_AREA_DEG = 1.5;
    private static final int MAX_AREA_RESULTS = 400;

    private record CachedElements(JsonNode elements, long loadedAt) {}

    private final RestClient restClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final GeoUtils geoUtils;
    // Gleiche Abfrage (gleicher Ausschnitt bzw. gleiche Strecke) nicht erneut an Overpass schicken
    private final Map<String, CachedElements> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedElements> eldest) {
                    return size() > CACHE_SIZE;
                }
            });
    private volatile long outageUntil = 0;

    public PoiService(GeoUtils geoUtils) {
        this.geoUtils = geoUtils;

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(12000);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** geometry = GeoJSON-Koordinaten [lng, lat] */
    public PoiResult alongRoute(List<List<Double>> geometry) {
        if (geometry == null || geometry.size() < 2) {
            throw new IllegalArgumentException("Es wird eine berechnete Strecke benötigt.");
        }

        double[] cumulative = cumulativeKm(geometry);
        double totalKm = cumulative[cumulative.length - 1];
        String line = queryLine(geometry, cumulative, totalKm);

        String query = "[out:json][timeout:25];"
                + "(nwr[amenity=fuel](around:" + FUEL_RADIUS_M + "," + line + ");"
                + "nwr[highway~\"" + REST_AREAS + "\"](around:" + FUEL_RADIUS_M + "," + line + ");"
                + ");out center;";

        JsonNode elements = runQuery(query);
        if (elements == null) {
            return new PoiResult(false, List.of(), null);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        List<Poi> pois = new ArrayList<>();
        for (JsonNode element : elements) {
            Poi poi = toPoi(element, now);
            double[] position = positionAlong(geometry, cumulative, poi.lat(), poi.lng());
            pois.add(poi.along(position[0], position[1]));
        }
        pois.sort(Comparator.comparingDouble(Poi::km));

        return new PoiResult(true, pois, longestFuelGap(pois, totalKm));
    }

    /** Tankstellen und Raststaetten im Kartenausschnitt (ohne Route). */
    public PoiResult inArea(double south, double west, double north, double east) {
        if (north <= south || east <= west) {
            throw new IllegalArgumentException("Ungültiger Kartenausschnitt.");
        }
        if (north - south > MAX_AREA_DEG || east - west > MAX_AREA_DEG) {
            throw new IllegalArgumentException("Kartenausschnitt zu groß, bitte näher heranzoomen.");
        }

        String bbox = String.format(Locale.ROOT, "(%.5f,%.5f,%.5f,%.5f)", south, west, north, east);
        String query = "[out:json][timeout:25];"
                + "(nwr[amenity=fuel]" + bbox + ";"
                + "nwr[highway~\"" + REST_AREAS + "\"]" + bbox + ";"
                + ");out center " + MAX_AREA_RESULTS + ";";

        JsonNode elements = runQuery(query);
        if (elements == null) {
            return new PoiResult(false, List.of(), null);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        List<Poi> pois = new ArrayList<>();
        for (JsonNode element : elements) {
            pois.add(toPoi(element, now));
        }
        return new PoiResult(true, pois, null);
    }

    static Poi toPoi(JsonNode element, LocalDateTime now) {
        JsonNode tags = element.path("tags");
        // Knoten haben lat/lon direkt, Flaechen nur ihren Mittelpunkt
        JsonNode position = element.has("lat") ? element : element.path("center");
        double lat = position.path("lat").asDouble();
        double lng = position.path("lon").asDouble();

        String type = "fuel".equals(tags.path("amenity").asText()) ? "fuel" : tags.path("highway").asText("rest_area");
        String brand = firstText(tags, "brand", "operator");
        String name = firstText(tags, "name", "brand", "operator");
        String hours = firstText(tags, "opening_hours");
        // Automatentankstellen ohne Angabe sind praktisch immer rund um die Uhr offen
        if (hours == null && "yes".equals(tags.path("automated").asText())) hours = "24/7";

        List<String> fuels = new ArrayList<>();
        FUEL_TAGS.forEach((tag, label) -> {
            if ("yes".equals(tags.path(tag).asText())) fuels.add(label);
        });

        List<String> features = new ArrayList<>();
        FEATURE_TAGS.forEach((tag, label) -> {
            String value = tags.path(tag).asText("");
            if (!value.isEmpty() && !value.equals("no")) features.add(label);
        });
        if ("yes".equals(tags.path("automated").asText()) || "only".equals(tags.path("self_service").asText())) {
            features.add("Automat");
        }

        return new Poi(type, name, lat, lng, null, brand, null, hours, OpeningHours.isOpen(hours, now), fuels, features);
    }

    private JsonNode runQuery(String query) {
        long now = System.currentTimeMillis();
        CachedElements cached = cache.get(query);
        if (cached != null && now - cached.loadedAt() < CACHE_TTL_MS) {
            return cached.elements();
        }
        if (now < outageUntil) {
            return null;
        }

        String form = "data=" + URLEncoder.encode(query, StandardCharsets.UTF_8);
        long deadline = now + TOTAL_BUDGET_MS;

        for (String endpoint : ENDPOINTS) {
            for (int attempt = 0; attempt < 2 && System.currentTimeMillis() < deadline; attempt++) {
                try {
                    JsonNode elements = mapper.readTree(post(endpoint, form)).path("elements");
                    if (elements.isArray()) {
                        cache.put(query, new CachedElements(elements, System.currentTimeMillis()));
                        return elements;
                    }
                    break;
                } catch (HttpServerErrorException e) {
                    // ausgelastet: einmal kurz warten und denselben Server nochmal fragen
                    log.info("Overpass {} ausgelastet ({})", endpoint, e.getStatusCode());
                    if (!pause(RETRY_PAUSE_MS)) return null;
                } catch (Exception e) {
                    Throwable cause = e;
                    while (cause.getCause() != null) cause = cause.getCause();
                    log.info("Overpass {} nicht verfügbar: {}", endpoint, cause.toString());
                    break;
                }
            }
        }

        outageUntil = System.currentTimeMillis() + OUTAGE_PAUSE_MS;
        log.warn("Kein Overpass-Server erreichbar, nächster Versuch frühestens in {} s.", OUTAGE_PAUSE_MS / 1000);
        return null;
    }

    private String post(String endpoint, String form) {
        return restClient.post()
                .uri(endpoint)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header("User-Agent", "Motograph/1.0 (lokale Tourenplanung)")
                .body(form)
                .retrieve()
                .body(String.class);
    }

    private static boolean pause(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Ausgeduennte Linie "lat,lng,lat,lng,..." fuer around:-Abfragen. */
    private String queryLine(List<List<Double>> geometry, double[] cumulative, double totalKm) {
        double spacing = Math.max(MIN_SPACING_KM, totalKm / (MAX_QUERY_POINTS - 1));
        StringBuilder sb = new StringBuilder();
        double next = 0;

        for (int i = 0; i < geometry.size(); i++) {
            boolean last = i == geometry.size() - 1;
            if (cumulative[i] >= next || last) {
                if (!sb.isEmpty()) sb.append(',');
                sb.append(String.format(Locale.ROOT, "%.5f,%.5f", geometry.get(i).get(1), geometry.get(i).get(0)));
                next = cumulative[i] + spacing;
            }
        }
        return sb.toString();
    }

    private double[] cumulativeKm(List<List<Double>> geometry) {
        double[] cumulative = new double[geometry.size()];
        for (int i = 1; i < geometry.size(); i++) {
            List<Double> a = geometry.get(i - 1);
            List<Double> b = geometry.get(i);
            cumulative[i] = cumulative[i - 1] + geoUtils.haversine(a.get(1), a.get(0), b.get(1), b.get(0));
        }
        return cumulative;
    }

    /**
     * Streckenkilometer und Abstand zur Route (Fusspunkt auf dem naechsten Abschnitt) -> [km, offKm].
     * Mit Fusspunkt statt naechstem Linienpunkt, weil Autobahnen lange gerade Abschnitte ohne Zwischenpunkte haben.
     */
    private static double[] positionAlong(List<List<Double>> geometry, double[] cumulative, double lat, double lng) {
        double kx = 111.32 * Math.cos(Math.toRadians(lat));
        double ky = 110.574;
        double bestOff = Double.MAX_VALUE;
        double bestKm = 0;
        for (int i = 0; i < geometry.size() - 1; i++) {
            double ax = (geometry.get(i).get(0) - lng) * kx;
            double ay = (geometry.get(i).get(1) - lat) * ky;
            double dx = (geometry.get(i + 1).get(0) - geometry.get(i).get(0)) * kx;
            double dy = (geometry.get(i + 1).get(1) - geometry.get(i).get(1)) * ky;
            double len2 = dx * dx + dy * dy;
            double t = len2 > 0 ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2)) : 0;
            double off = Math.hypot(ax + dx * t, ay + dy * t);
            if (off < bestOff) {
                bestOff = off;
                bestKm = cumulative[i] + (cumulative[i + 1] - cumulative[i]) * t;
            }
        }
        return new double[]{Math.round(bestKm * 10) / 10.0, Math.round(bestOff * 100) / 100.0};
    }

    private FuelGap longestFuelGap(List<Poi> pois, double totalKm) {
        List<Double> stops = new ArrayList<>();
        stops.add(0.0);
        pois.stream().filter(p -> "fuel".equals(p.type())).forEach(p -> stops.add(p.km()));
        stops.add(Math.round(totalKm * 10) / 10.0);

        FuelGap longest = null;
        for (int i = 1; i < stops.size(); i++) {
            double length = stops.get(i) - stops.get(i - 1);
            if (longest == null || length > longest.lengthKm()) {
                longest = new FuelGap(stops.get(i - 1), stops.get(i), Math.round(length * 10) / 10.0);
            }
        }
        return longest;
    }

    private static String firstText(JsonNode tags, String... keys) {
        for (String key : keys) {
            String value = tags.path(key).asText("");
            if (!value.isBlank()) return value;
        }
        return null;
    }
}
