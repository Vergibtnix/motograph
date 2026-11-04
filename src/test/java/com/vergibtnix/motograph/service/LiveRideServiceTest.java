package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.util.GeoUtils;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class LiveRideServiceTest {

    private static final long NOW = 1_000_000_000L;

    private static LiveRideService.Rider rider(long id, Double km, Double offKm) {
        LiveRideService.Rider r = new LiveRideService.Rider(id, "fahrer" + id);
        r.lat = 47.0;
        r.lng = 11.0;
        r.km = km;
        r.offKm = offKm;
        r.connections = 1;
        r.updatedAt = NOW - 1000;
        return r;
    }

    private static Map<Long, String> statuses(List<LiveRideService.Rider> riders, boolean hasRoute) {
        return LiveRideService.evaluate(riders, hasRoute, NOW).stream()
                .collect(Collectors.toMap(LiveRideService.RiderView::userId, LiveRideService.RiderView::status));
    }

    @Test
    void riderFarBehindLeaderIsDropped() {
        var result = statuses(List.of(rider(1, 30.0, 0.05), rider(2, 29.0, 0.1), rider(3, 25.0, 0.02)), true);
        assertThat(result).containsEntry(1L, "lead").containsEntry(2L, "ok").containsEntry(3L, "dropped");
    }

    @Test
    void offRouteStaleOfflineAndWaitingAreReported() {
        LiveRideService.Rider off = rider(1, 10.0, 2.5);
        LiveRideService.Rider stale = rider(2, 9.0, 0.1);
        stale.updatedAt = NOW - LiveRideService.STALE_MS - 1;
        LiveRideService.Rider offline = rider(3, 9.0, 0.1);
        offline.connections = 0;
        LiveRideService.Rider waiting = rider(4, null, null);
        waiting.lat = null;
        LiveRideService.Rider alone = rider(5, 9.5, 0.1);

        var result = statuses(List.of(off, stale, offline, waiting, alone), true);
        assertThat(result).containsEntry(1L, "off").containsEntry(2L, "stale")
                .containsEntry(3L, "offline").containsEntry(4L, "waiting")
                // nur einer auf der Route -> keine "Spitze"
                .containsEntry(5L, "ok");
    }

    @Test
    void withoutRouteRiderFarFromGroupIsDropped() {
        LiveRideService.Rider a = rider(1, null, null);
        LiveRideService.Rider b = rider(2, null, null);
        b.lat = 47.001;
        LiveRideService.Rider far = rider(3, null, null);
        far.lat = 47.1; // ~11 km noerdlich

        var result = statuses(List.of(a, b, far), false);
        assertThat(result).containsEntry(1L, "ok").containsEntry(2L, "ok").containsEntry(3L, "dropped");
    }

    @Test
    void progressOnRoundTripStaysNearPreviousPosition() {
        // Rundtour: 20 km nach Norden und auf derselben Linie zurueck (Start = Ziel)
        List<List<Double>> line = new ArrayList<>();
        for (int i = 0; i <= 200; i++) line.add(List.of(11.0, 47.0 + 0.0009 * i));
        for (int i = 199; i >= 0; i--) line.add(List.of(11.0, 47.0 + 0.0009 * i));
        double[] km = GeoUtils.cumulativeKm(line);

        // kurz nach dem Start: ohne Vorwissen vorne, mit Vorwissen ebenfalls vorne
        double[] start = LiveRideService.progressOnRoute(line, km, 47.0009, 11.0, null);
        assertThat(start[0]).isLessThan(1);

        // auf dem Rueckweg (bei km ~35) an derselben Stelle wie km ~5: bleibt beim Rueckweg
        double[] back = LiveRideService.progressOnRoute(line, km, 47.0 + 0.0009 * 45, 11.0, 34.0);
        assertThat(back[0]).isGreaterThan(30);
    }
}
