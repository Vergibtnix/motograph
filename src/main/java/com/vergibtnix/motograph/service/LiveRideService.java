package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.RideParticipant.Status;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.RideParticipantRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import com.vergibtnix.motograph.util.GeoUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Live-Positionen der Fahrer einer Ausfahrt (nur im Speicher, nichts wird dauerhaft gespeichert).
 * Jede neue Position wird an alle verbundenen Fahrer der Gruppe verteilt, inklusive Auswertung,
 * wer abgehaengt ist.
 */
@Service
public class LiveRideService {

    private static final Logger log = LoggerFactory.getLogger(LiveRideService.class);

    /** So weit hinter der Spitze (Streckenkilometer) gilt man als abgehaengt */
    static final double DROPPED_GAP_KM = 2.5;
    /** Ohne Route: so weit vom Gruppenmittelpunkt entfernt gilt man als abgehaengt */
    static final double DROPPED_SPREAD_KM = 3.0;
    /** So weit neben der Route gilt man als abseits */
    static final double OFF_ROUTE_KM = 1.0;
    /** So lange ohne neue Position gilt das Signal als verloren */
    static final long STALE_MS = 90_000;
    /** Gruppen ohne Verbindung werden nach dieser Zeit vergessen */
    private static final long FORGET_MS = 60 * 60_000;

    /**
     * status: lead (vorne), ok, dropped (abgehaengt), off (abseits der Route), stale (Signal weg),
     * offline (Seite geschlossen), waiting (verbunden, aber noch keine Position).
     * km = Streckenkilometer auf der Route, gapKm = Abstand zur Spitze bzw. zum Gruppenmittelpunkt.
     */
    public record RiderView(Long userId, String username, Double lat, Double lng, Double speedKmh, Double heading,
                            Double accuracy, long updatedAt, boolean online,
                            Double km, Double offKm, Double gapKm, String status) {}

    public record Snapshot(String type, long serverTime, Long rideId, boolean hasRoute, double routeKm,
                           List<RiderView> riders) {}

    /** Veraenderlicher Zustand eines Fahrers (Zugriff nur synchronisiert ueber die Gruppe) */
    static final class Rider {
        final Long userId;
        final String username;
        Double lat;
        Double lng;
        Double speedKmh;
        Double heading;
        Double accuracy;
        long updatedAt;
        int connections;
        Double km;
        Double offKm;

        Rider(Long userId, String username) {
            this.userId = userId;
            this.username = username;
        }
    }

    private static final class Group {
        final Long rideId;
        List<List<Double>> line;
        double[] lineKm;
        final Map<Long, Rider> riders = new LinkedHashMap<>();
        final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();
        long lastActivity = System.currentTimeMillis();

        Group(Long rideId, List<List<Double>> line) {
            this.rideId = rideId;
            this.line = line;
            this.lineKm = GeoUtils.cumulativeKm(line);
        }

        boolean hasRoute() {
            return line.size() >= 2;
        }
    }

    private final Map<Long, Group> groups = new ConcurrentHashMap<>();
    private final RideRepository rideRepository;
    private final RideParticipantRepository participantRepository;
    private final ObjectMapper mapper = new ObjectMapper();

    public LiveRideService(RideRepository rideRepository, RideParticipantRepository participantRepository) {
        this.rideRepository = rideRepository;
        this.participantRepository = participantRepository;
    }

    /** Mitmachen darf, wer die Ausfahrt angelegt oder zu-/vielleicht zugesagt hat. */
    public boolean mayJoin(Long rideId, User user) {
        Optional<Ride> ride = rideRepository.findById(rideId);
        if (ride.isEmpty()) return false;
        if (Objects.equals(ride.get().getOrganizer().getId(), user.getId())) return true;
        return participantRepository.findByRideIdAndUserId(rideId, user.getId())
                .map(p -> p.getStatus() == Status.YES || p.getStatus() == Status.MAYBE)
                .orElse(false);
    }

    public int onlineCount(Long rideId) {
        Group group = groups.get(rideId);
        if (group == null) return 0;
        synchronized (group) {
            return (int) group.riders.values().stream().filter(r -> r.connections > 0).count();
        }
    }

    public void join(Long rideId, WebSocketSession session, Long userId, String username) {
        Group group = groups.computeIfAbsent(rideId, id -> new Group(id, loadLine(id)));
        group.sessions.add(session);
        synchronized (group) {
            group.riders.computeIfAbsent(userId, id -> new Rider(id, username)).connections++;
            group.lastActivity = System.currentTimeMillis();
        }
        broadcast(group);
    }

    public void leave(Long rideId, WebSocketSession session, Long userId) {
        Group group = groups.get(rideId);
        if (group == null) return;
        group.sessions.remove(session);
        synchronized (group) {
            Rider rider = group.riders.get(userId);
            if (rider != null) rider.connections = Math.max(0, rider.connections - 1);
        }
        broadcast(group);
    }

    public void position(Long rideId, Long userId, double lat, double lng, Double speedKmh, Double heading, Double accuracy) {
        if (!Double.isFinite(lat) || !Double.isFinite(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) return;
        Group group = groups.get(rideId);
        if (group == null) return;

        synchronized (group) {
            Rider rider = group.riders.get(userId);
            if (rider == null) return;
            rider.lat = lat;
            rider.lng = lng;
            rider.speedKmh = finiteOrNull(speedKmh);
            rider.heading = finiteOrNull(heading);
            rider.accuracy = finiteOrNull(accuracy);
            rider.updatedAt = System.currentTimeMillis();
            if (group.hasRoute()) {
                double[] progress = progressOnRoute(group.line, group.lineKm, lat, lng, rider.km);
                rider.km = progress[0];
                rider.offKm = progress[1];
            }
            group.lastActivity = rider.updatedAt;
        }
        broadcast(group);
    }

    /** Route der Ausfahrt wurde geaendert: neue Strecke verwenden, Fortschritt neu bestimmen. */
    public void routeChanged(Long rideId) {
        Group group = groups.get(rideId);
        if (group == null) return;
        List<List<Double>> line = loadLine(rideId);
        synchronized (group) {
            group.line = line;
            group.lineKm = GeoUtils.cumulativeKm(line);
            for (Rider rider : group.riders.values()) {
                rider.km = null;
                rider.offKm = null;
                if (rider.lat != null && group.hasRoute()) {
                    double[] progress = progressOnRoute(group.line, group.lineKm, rider.lat, rider.lng, null);
                    rider.km = progress[0];
                    rider.offKm = progress[1];
                }
            }
        }
        broadcast(group);
    }

    /** Wird die Ausfahrt geloescht, alle Verbindungen beenden. */
    public void closeGroup(Long rideId) {
        Group group = groups.remove(rideId);
        if (group == null) return;
        for (WebSocketSession session : group.sessions) {
            try {
                session.close(CloseStatus.NORMAL.withReason("Ausfahrt geloescht"));
            } catch (IOException ignored) {
                // Verbindung ist ohnehin weg
            }
        }
    }

    /** Regelmaessig neu verteilen, damit "Signal verloren" auch ohne neue Positionen erkannt wird. */
    @Scheduled(fixedRate = 15_000)
    public void tick() {
        long now = System.currentTimeMillis();
        groups.values().removeIf(g -> g.sessions.isEmpty() && now - g.lastActivity > FORGET_MS);
        groups.values().stream().filter(g -> !g.sessions.isEmpty()).forEach(this::broadcast);
    }

    private void broadcast(Group group) {
        String json;
        synchronized (group) {
            Snapshot snapshot = new Snapshot("riders", System.currentTimeMillis(), group.rideId, group.hasRoute(),
                    group.hasRoute() ? group.lineKm[group.lineKm.length - 1] : 0,
                    evaluate(group.riders.values(), group.hasRoute(), System.currentTimeMillis()));
            try {
                json = mapper.writeValueAsString(snapshot);
            } catch (IOException e) {
                log.warn("Live-Snapshot nicht serialisierbar", e);
                return;
            }
        }

        TextMessage message = new TextMessage(json);
        for (WebSocketSession session : group.sessions) {
            if (!session.isOpen()) {
                group.sessions.remove(session);
                continue;
            }
            try {
                session.sendMessage(message);
            } catch (Exception e) {
                // langsame/abgerissene Verbindung: nicht die ganze Gruppe aufhalten
                log.debug("Live-Nachricht an {} fehlgeschlagen: {}", session.getId(), e.getMessage());
            }
        }
    }

    /** Auswertung, wer vorne, dabei oder abgehaengt ist (ohne Seiteneffekte, daher gut testbar). */
    static List<RiderView> evaluate(Collection<Rider> riders, boolean hasRoute, long now) {
        List<Rider> active = riders.stream()
                .filter(r -> r.lat != null && r.connections > 0 && now - r.updatedAt <= STALE_MS)
                .toList();

        Double leaderKm = null;
        double[] center = null;
        if (hasRoute) {
            leaderKm = active.stream()
                    .filter(r -> r.km != null && r.offKm != null && r.offKm <= OFF_ROUTE_KM)
                    .map(r -> r.km).max(Double::compare).orElse(null);
        } else if (active.size() >= 2) {
            center = medianCenter(active);
        }
        long onRoute = active.stream().filter(r -> r.offKm != null && r.offKm <= OFF_ROUTE_KM).count();

        List<RiderView> views = new ArrayList<>();
        for (Rider r : riders) {
            String status;
            Double gap = null;
            if (r.connections == 0) {
                status = "offline";
            } else if (r.lat == null) {
                status = "waiting";
            } else if (now - r.updatedAt > STALE_MS) {
                status = "stale";
            } else if (hasRoute) {
                if (r.offKm == null || r.offKm > OFF_ROUTE_KM) {
                    status = "off";
                } else {
                    gap = leaderKm == null ? 0 : leaderKm - r.km;
                    if (gap > DROPPED_GAP_KM) status = "dropped";
                    else status = gap == 0 && onRoute >= 2 ? "lead" : "ok";
                }
            } else if (center != null) {
                gap = GeoUtils.distanceKm(r.lat, r.lng, center[0], center[1]);
                status = gap > DROPPED_SPREAD_KM ? "dropped" : "ok";
            } else {
                status = "ok";
            }

            views.add(new RiderView(r.userId, r.username, r.lat, r.lng, r.speedKmh, r.heading, r.accuracy,
                    r.updatedAt, r.connections > 0, r.km, r.offKm, gap, status));
        }
        return views;
    }

    /**
     * [Streckenkilometer, Abstand zur Route] des naechsten Routenpunkts.
     * Mit bekannter letzter Position zuerst in der Naehe davon suchen, damit man bei Rundtouren
     * (Start = Ziel) nicht ploetzlich am Ende der Route landet.
     */
    static double[] progressOnRoute(List<List<Double>> line, double[] lineKm, double lat, double lng, Double previousKm) {
        if (previousKm != null) {
            double[] near = nearest(line, lineKm, lat, lng, previousKm - 5, previousKm + 20);
            if (near[1] <= OFF_ROUTE_KM) return near;
        }
        return nearest(line, lineKm, lat, lng, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
    }

    private static double[] nearest(List<List<Double>> line, double[] lineKm, double lat, double lng, double fromKm, double toKm) {
        double best = Double.POSITIVE_INFINITY;
        double bestKm = 0;
        for (int i = 0; i < line.size(); i++) {
            if (lineKm[i] < fromKm || lineKm[i] > toKm) continue;
            List<Double> p = line.get(i);
            double d = GeoUtils.distanceKm(lat, lng, p.get(1), p.get(0));
            if (d < best) {
                best = d;
                bestKm = lineKm[i];
            }
        }
        return new double[]{bestKm, best};
    }

    private static double[] medianCenter(List<Rider> riders) {
        double[] lats = riders.stream().mapToDouble(r -> r.lat).sorted().toArray();
        double[] lngs = riders.stream().mapToDouble(r -> r.lng).sorted().toArray();
        return new double[]{median(lats), median(lngs)};
    }

    private static double median(double[] sorted) {
        int mid = sorted.length / 2;
        return sorted.length % 2 == 1 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
    }

    private List<List<Double>> loadLine(Long rideId) {
        return rideRepository.findById(rideId)
                .map(Ride::getRoute)
                .map(route -> route.getGeometryJson())
                .filter(json -> !json.isBlank())
                .map(json -> {
                    try {
                        return mapper.readValue(json, new TypeReference<List<List<Double>>>() {});
                    } catch (IOException e) {
                        log.warn("Routengeometrie der Ausfahrt {} nicht lesbar", rideId, e);
                        return List.<List<Double>>of();
                    }
                })
                .orElse(List.of());
    }

    private static Double finiteOrNull(Double value) {
        return value != null && Double.isFinite(value) ? value : null;
    }
}
