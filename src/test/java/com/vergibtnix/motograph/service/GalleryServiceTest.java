package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.RouteRatingRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class GalleryServiceTest {

    private final RouteRepository routes = mock(RouteRepository.class);
    private final RouteRatingRepository ratings = mock(RouteRatingRepository.class);
    private final GalleryService service = new GalleryService(routes, ratings);

    private static Route route(long id, String name, double km, Double curviness, String geometry, String waypoints) {
        Route r = new Route(name, km, 100, new User("fahrer" + id, "geheim@example.com", null));
        ReflectionTestUtils.setField(r, "id", id);
        r.setCurviness(curviness);
        r.setGeometryJson(geometry);
        r.setWaypointsJson(waypoints);
        r.setShareToken("token" + id);
        r.setPublished(true);
        return r;
    }

    private List<GalleryService.GalleryRoute> search(GalleryService.Query query) {
        return service.search(query);
    }

    @Test
    void filtersByTextLengthCurvinessAndRadius() {
        Route tegernsee = route(1, "Tegernsee-Runde", 120, 140.0, "[[11.75,47.71],[11.80,47.70]]",
                "[{\"label\":\"Gmund am Tegernsee, Bayern\",\"lat\":47.71,\"lng\":11.75}]");
        Route dolomiten = route(2, "Sella Ronda", 60, 320.0, "[[11.80,46.55],[11.85,46.50]]",
                "[{\"label\":\"Canazei\",\"lat\":46.55,\"lng\":11.8}]");
        Route autobahn = route(3, "Schnell nach Hause", 300, 20.0, "[[11.5,48.1],[13.0,47.8]]", "[]");
        when(routes.findByPublishedTrueAndShareTokenIsNotNull()).thenReturn(List.of(tegernsee, dolomiten, autobahn));
        List<Object[]> summary = new ArrayList<>();
        summary.add(new Object[]{2L, 4.5, 4L});
        when(ratings.summaries()).thenReturn(summary);

        assertThat(search(new GalleryService.Query("gmund", null, null, null, null, null, null, null)))
                .extracting(GalleryService.GalleryRoute::name).containsExactly("Tegernsee-Runde");
        assertThat(search(new GalleryService.Query(null, 50.0, 200.0, 80.0, null, null, null, null)))
                .extracting(GalleryService.GalleryRoute::name).containsExactly("Sella Ronda", "Tegernsee-Runde");
        // 30 km um Bad Wiessee
        var near = search(new GalleryService.Query(null, null, null, null, 47.71, 11.72, 30.0, null));
        assertThat(near).extracting(GalleryService.GalleryRoute::name).containsExactly("Tegernsee-Runde");
        assertThat(near.get(0).distanceToKm()).isLessThan(3);
        assertThat(near.get(0).sharedBy()).isEqualTo("fahrer1");
    }

    @Test
    void ratingSortPrefersManyGoodRatingsOverOneFiveStar() {
        Route few = route(1, "Eine 5", 100, null, null, null);
        Route many = route(2, "Viele 4,6", 100, null, null, null);
        Route none = route(3, "Ohne", 100, null, null, null);
        when(routes.findByPublishedTrueAndShareTokenIsNotNull()).thenReturn(List.of(none, few, many));
        List<Object[]> summary = new ArrayList<>();
        summary.add(new Object[]{1L, 5.0, 1L});
        summary.add(new Object[]{2L, 4.6, 10L});
        when(ratings.summaries()).thenReturn(summary);

        assertThat(search(new GalleryService.Query(null, null, null, null, null, null, null, GalleryService.Sort.RATING)))
                .extracting(GalleryService.GalleryRoute::name).containsExactly("Viele 4,6", "Eine 5", "Ohne");
    }

    @Test
    void unsharedRouteIsNeverPublished() {
        Route r = route(1, "x", 1, null, null, null);
        r.setShareToken(null);
        assertThat(r.isPublished()).isFalse();
    }
}
