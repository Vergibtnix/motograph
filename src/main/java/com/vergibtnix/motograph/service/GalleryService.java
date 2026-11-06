package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.repository.RouteRatingRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import com.vergibtnix.motograph.util.GeoUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Oeffentliche Routen-Galerie: veroeffentlichte Routen durchsuchen (Text, Umkreis, Laenge, Kurvigkeit).
 * Ohne Anmeldung erreichbar, daher nur oeffentliche Felder (kein E-Mail, nur Benutzername).
 */
@Service
public class GalleryService {

    private static final int MAX_RESULTS = 100;
    private static final int PREVIEW_POINTS = 120;

    public enum Sort { RATING, NEWEST, SHORTEST, LONGEST, CURVY, NEAREST }

    /** Filter; alle Felder optional. near* = Umkreis um einen Ort (z.B. aus der Ortssuche). */
    public record Query(String text, Double minKm, Double maxKm, Double minCurviness,
                        Double nearLat, Double nearLng, Double radiusKm, Sort sort) {}

    /**
     * preview = ausgeduennte Strecke [[lng, lat], ...] fuer die Kartenvorschau, distanceToKm = Abstand
     * der Strecke zum gesuchten Ort (nur bei Umkreissuche).
     */
    public record GalleryRoute(Long id, String token, String name, double distanceKm, Double durationMin,
                               double elevationGain, Double curviness, Double averageRating, long ratingCount,
                               String sharedBy, String start, String end, List<List<Double>> preview,
                               long createdAt, Double distanceToKm) {}

    private final RouteRepository routeRepository;
    private final RouteRatingRepository ratingRepository;
    private final ObjectMapper mapper = new ObjectMapper();

    public GalleryService(RouteRepository routeRepository, RouteRatingRepository ratingRepository) {
        this.routeRepository = routeRepository;
        this.ratingRepository = ratingRepository;
    }

    @Transactional(readOnly = true)
    public List<GalleryRoute> search(Query query) {
        Map<Long, double[]> ratings = new HashMap<>();
        for (Object[] row : ratingRepository.summaries()) {
            ratings.put((Long) row[0], new double[]{((Number) row[1]).doubleValue(), ((Number) row[2]).doubleValue()});
        }

        String text = query.text() == null ? "" : query.text().trim().toLowerCase(Locale.ROOT);
        boolean near = query.nearLat() != null && query.nearLng() != null;
        double radius = query.radiusKm() == null ? 50 : Math.max(1, Math.min(500, query.radiusKm()));

        List<GalleryRoute> result = new ArrayList<>();
        for (Route route : routeRepository.findByPublishedTrueAndShareTokenIsNotNull()) {
            if (query.minKm() != null && route.getDistanceKm() < query.minKm()) continue;
            if (query.maxKm() != null && route.getDistanceKm() > query.maxKm()) continue;
            if (query.minCurviness() != null && (route.getCurviness() == null || route.getCurviness() < query.minCurviness())) continue;

            List<Map<String, Object>> waypoints = read(route.getWaypointsJson(), new TypeReference<>() {});
            if (!text.isEmpty() && !matches(route, waypoints, text)) continue;

            List<List<Double>> geometry = read(route.getGeometryJson(), new TypeReference<>() {});
            Double distanceTo = null;
            if (near) {
                distanceTo = distanceTo(geometry, waypoints, query.nearLat(), query.nearLng());
                if (distanceTo == null || distanceTo > radius) continue;
            }

            double[] rating = ratings.get(route.getId());
            result.add(new GalleryRoute(route.getId(), route.getShareToken(), route.getName(), route.getDistanceKm(),
                    route.getDurationMin(), route.getElevationGain(), route.getCurviness(),
                    rating == null ? null : Math.round(rating[0] * 10) / 10.0, rating == null ? 0 : (long) rating[1],
                    route.getUser() != null ? route.getUser().getUsername() : null,
                    label(waypoints, 0), label(waypoints, waypoints.size() - 1),
                    preview(geometry), route.getCreatedAt() == null ? 0 : route.getCreatedAt().toEpochMilli(),
                    distanceTo == null ? null : Math.round(distanceTo * 10) / 10.0));
        }

        result.sort(comparator(query.sort() == null ? (near ? Sort.NEAREST : Sort.RATING) : query.sort()));
        return result.size() > MAX_RESULTS ? result.subList(0, MAX_RESULTS) : result;
    }

    static Comparator<GalleryRoute> comparator(Sort sort) {
        Comparator<GalleryRoute> newest = Comparator.comparingLong(GalleryRoute::createdAt).reversed();
        return switch (sort) {
            // Bayes-artig: wenige 5-Sterne-Bewertungen sollen nicht automatisch vor vielen 4,5ern landen
            case RATING -> Comparator.comparingDouble(GalleryService::ratingScore).reversed().thenComparing(newest);
            case NEWEST -> newest;
            case SHORTEST -> Comparator.comparingDouble(GalleryRoute::distanceKm);
            case LONGEST -> Comparator.comparingDouble(GalleryRoute::distanceKm).reversed();
            case CURVY -> Comparator.comparingDouble((GalleryRoute r) -> r.curviness() == null ? 0 : r.curviness()).reversed();
            case NEAREST -> Comparator.comparingDouble((GalleryRoute r) -> r.distanceToKm() == null ? Double.MAX_VALUE : r.distanceToKm())
                    .thenComparing(Comparator.comparingDouble(GalleryService::ratingScore).reversed());
        };
    }

    /** Durchschnitt, gezogen Richtung 3 Sterne, solange es nur wenige Bewertungen gibt */
    static double ratingScore(GalleryRoute r) {
        if (r.averageRating() == null || r.ratingCount() == 0) return 0;
        double prior = 3, weight = 2;
        return (r.averageRating() * r.ratingCount() + prior * weight) / (r.ratingCount() + weight);
    }

    private static boolean matches(Route route, List<Map<String, Object>> waypoints, String text) {
        StringBuilder haystack = new StringBuilder(route.getName() == null ? "" : route.getName());
        for (Map<String, Object> w : waypoints) {
            Object label = w.get("label");
            if (label != null) haystack.append(' ').append(label);
        }
        if (route.getUser() != null) haystack.append(' ').append(route.getUser().getUsername());
        String lower = haystack.toString().toLowerCase(Locale.ROOT);
        for (String word : text.split("\\s+")) {
            if (!lower.contains(word)) return false;
        }
        return true;
    }

    /** Kleinster Abstand der Strecke (oder, ohne Strecke, der Wegpunkte) zum Ort */
    static Double distanceTo(List<List<Double>> geometry, List<Map<String, Object>> waypoints, double lat, double lng) {
        double best = Double.MAX_VALUE;
        if (geometry.size() >= 2) {
            int step = Math.max(1, geometry.size() / 400);
            for (int i = 0; i < geometry.size(); i += step) {
                List<Double> p = geometry.get(i);
                best = Math.min(best, GeoUtils.distanceKm(lat, lng, p.get(1), p.get(0)));
            }
        } else {
            for (Map<String, Object> w : waypoints) {
                if (w.get("lat") instanceof Number la && w.get("lng") instanceof Number lo) {
                    best = Math.min(best, GeoUtils.distanceKm(lat, lng, la.doubleValue(), lo.doubleValue()));
                }
            }
        }
        return best == Double.MAX_VALUE ? null : best;
    }

    private static List<List<Double>> preview(List<List<Double>> geometry) {
        if (geometry.size() <= PREVIEW_POINTS) return geometry;
        List<List<Double>> preview = new ArrayList<>(PREVIEW_POINTS + 1);
        double step = (geometry.size() - 1) / (double) (PREVIEW_POINTS - 1);
        for (int i = 0; i < PREVIEW_POINTS; i++) {
            List<Double> p = geometry.get((int) Math.round(i * step));
            preview.add(List.of(Math.round(p.get(0) * 1e5) / 1e5, Math.round(p.get(1) * 1e5) / 1e5));
        }
        return preview;
    }

    private static String label(List<Map<String, Object>> waypoints, int index) {
        if (index < 0 || index >= waypoints.size()) return null;
        Object label = waypoints.get(index).get("label");
        if (label == null) return null;
        String[] parts = label.toString().split(",");
        return parts[0].trim();
    }

    private <T> List<T> read(String json, TypeReference<List<T>> type) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<T> list = mapper.readValue(json, type);
            return list == null ? List.of() : list;
        } catch (Exception e) {
            return List.of();
        }
    }
}
