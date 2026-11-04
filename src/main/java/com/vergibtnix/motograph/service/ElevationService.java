package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.util.ElevationUtils;
import com.vergibtnix.motograph.util.GeoUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Hoehenmeter und Hoehenprofil ueber die kostenlose Open-Meteo Elevation API (90 m Hoehenmodell).
 */
@Service
public class ElevationService {

    /** profile = [[km, hoeheInMetern], ...] */
    public record ElevationResult(double gain, double loss, List<List<Double>> profile) {}

    private static final Logger log = LoggerFactory.getLogger(ElevationService.class);
    private static final String BASE_URL = "https://api.open-meteo.com/v1/elevation";
    private static final int MAX_POINTS_PER_REQUEST = 100;
    private static final int MAX_SAMPLES = 200;
    private static final double SAMPLE_SPACING_KM = 0.25;
    private static final double NOISE_THRESHOLD_M = 4;

    private final RestClient restClient;
    private final ObjectMapper mapper = new ObjectMapper();
    private final GeoUtils geoUtils;
    private final ElevationUtils elevationUtils;

    public ElevationService(GeoUtils geoUtils, ElevationUtils elevationUtils) {
        this.geoUtils = geoUtils;
        this.elevationUtils = elevationUtils;

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(15000);
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** geometry = GeoJSON-Koordinaten [lng, lat]. Liefert null, wenn der Dienst nicht erreichbar ist. */
    public ElevationResult profile(List<List<Double>> geometry) {
        if (geometry == null || geometry.size() < 2) {
            return null;
        }

        try {
            List<double[]> samples = sampleAlong(geometry);
            double[] heights = fetchHeights(samples);

            List<List<Double>> profile = new ArrayList<>(samples.size());
            for (int i = 0; i < samples.size(); i++) {
                profile.add(List.of(round(samples.get(i)[2], 2), round(heights[i], 0)));
            }

            double[] gainLoss = elevationUtils.calculateGainAndLoss(heights, NOISE_THRESHOLD_M);
            return new ElevationResult(Math.round(gainLoss[0]), Math.round(gainLoss[1]), profile);
        } catch (Exception e) {
            log.warn("Hoehenprofil konnte nicht geladen werden: {}", e.getMessage());
            return null;
        }
    }

    /** Gleichmaessig verteilte Punkte entlang der Strecke: [lat, lng, km]. */
    private List<double[]> sampleAlong(List<List<Double>> geometry) {
        double[] cumulative = new double[geometry.size()];
        for (int i = 1; i < geometry.size(); i++) {
            cumulative[i] = cumulative[i - 1] + distance(geometry.get(i - 1), geometry.get(i));
        }
        double total = cumulative[cumulative.length - 1];

        int count = (int) Math.max(2, Math.min(MAX_SAMPLES, Math.ceil(total / SAMPLE_SPACING_KM) + 1));
        List<double[]> samples = new ArrayList<>(count);
        int segment = 1;

        for (int s = 0; s < count; s++) {
            double target = total * s / (count - 1);
            while (segment < cumulative.length - 1 && cumulative[segment] < target) {
                segment++;
            }
            List<Double> a = geometry.get(segment - 1);
            List<Double> b = geometry.get(segment);
            double span = cumulative[segment] - cumulative[segment - 1];
            double t = span > 0 ? (target - cumulative[segment - 1]) / span : 0;
            t = Math.max(0, Math.min(1, t));
            double lng = a.get(0) + (b.get(0) - a.get(0)) * t;
            double lat = a.get(1) + (b.get(1) - a.get(1)) * t;
            samples.add(new double[]{lat, lng, target});
        }
        return samples;
    }

    private double[] fetchHeights(List<double[]> samples) throws Exception {
        double[] heights = new double[samples.size()];

        for (int from = 0; from < samples.size(); from += MAX_POINTS_PER_REQUEST) {
            List<double[]> chunk = samples.subList(from, Math.min(samples.size(), from + MAX_POINTS_PER_REQUEST));
            String lats = chunk.stream().map(p -> String.format(Locale.ROOT, "%.5f", p[0])).collect(Collectors.joining(","));
            String lngs = chunk.stream().map(p -> String.format(Locale.ROOT, "%.5f", p[1])).collect(Collectors.joining(","));

            String body = restClient.get()
                    .uri(BASE_URL + "?latitude=" + lats + "&longitude=" + lngs)
                    .retrieve()
                    .body(String.class);

            JsonNode values = mapper.readTree(body).path("elevation");
            if (!values.isArray() || values.size() != chunk.size()) {
                throw new IllegalStateException("Unerwartete Antwort der Elevation API");
            }
            for (int i = 0; i < chunk.size(); i++) {
                heights[from + i] = values.get(i).asDouble();
            }
        }
        return heights;
    }

    private double distance(List<Double> a, List<Double> b) {
        return geoUtils.haversine(a.get(1), a.get(0), b.get(1), b.get(0));
    }

    private static double round(double value, int decimals) {
        double factor = Math.pow(10, decimals);
        return Math.round(value * factor) / factor;
    }
}
