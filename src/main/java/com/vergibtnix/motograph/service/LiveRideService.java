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
                            Double km, Double offKm, Double gapKm, String status,
                            Double rallyKm, Double etaMin) {}

    /** Sammelpunkt, den der Tourguide gesetzt hat. km = Streckenkilometer, wenn er auf der Route liegt */
    public record RallyView(double lat, double lng, String label, String setBy, long setAt, Double km) {}

    /**
     * Vorschlag fuer einen sicheren Halt vor der Gruppe (Tankstelle, Raststaette, Rastplatz), solange jemand
     * abgehaengt ist. aheadKm = Strecke von der Spitze (bzw. vom Gruppenmittelpunkt) bis dahin.
     */
    public record SuggestionView(String type, String name, double lat, double lng, Double km, double aheadKm) {}

    /**
     * Durchsage des Organisators ("Naechste Raststaette Halt", "Achtung Unfall - LANGSAM" ...), erscheint bei
     * allen als Popup. level: info, warn, danger. acks = wer "Verstanden" gedrueckt hat.
     */
    public record NoticeView(long id, String kind, String icon, String title, String text, String level,
                             String from, long at, List<Long> acks) {}

    public record Snapshot(String type, long serverTime, Long rideId, boolean hasRoute, double routeKm,
                           Long organizerId, RallyView rally, SuggestionView suggestion,
                           List<RiderView> riders, NoticeView notice) {}

    /** Vorgefertigte Durchsagen; "custom" = nur Freitext */
    record NoticeType(String icon, String title, String level) {}

    static final Map<String, NoticeType> NOTICE_TYPES = Map.of(
            "rest", new NoticeType("☕", "Nächste Raststätte: Halt", "info"),
            "fuel", new NoticeType("⛽", "Nächste Tankstelle: Tankstopp", "info"),
            "pause", new NoticeType("🅿", "Nächster Parkplatz: kurze Pause", "info"),
            "regroup", new NoticeType("🔁", "Gruppe sammeln – bitte aufschließen", "info"),
            "slow", new NoticeType("🐢", "Tempo raus – langsamer fahren", "warn"),
            "accident", new NoticeType("🚨", "Achtung Unfall – LANGSAM!", "danger"),
            "danger", new NoticeType("⚠", "Gefahrenstelle – Vorsicht!", "danger"),
            "stop", new NoticeType("🛑", "Sofort sicher anhalten!", "danger"),
            "custom", new NoticeType("📢", "Durchsage", "info"));

    /** Durchsage: so lang darf der Zusatztext sein */
    static final int MAX_NOTICE_TEXT = 140;
    /** So lange bleibt eine Durchsage aktiv (neu Verbundene sehen sie noch) */
    static final long NOTICE_TTL_MS = 15 * 60_000;
    /** Schutz vor versehentlichem Mehrfach-Tippen */
    static final long NOTICE_MIN_INTERVAL_MS = 2_000;
    /** Wer innerhalb dieser Zeit eine Position geschickt hat, hat die Live-Karte offen -> kein Push noetig */
    static final long PUSH_SKIP_ACTIVE_MS = 30_000;

    /** Durchsage-Zustand (Zugriff nur synchronisiert ueber die Gruppe) */
    record Notice(long id, String kind, String text, String from, long at, Set<Long> acks) {}

    /** Sammelpunkt-Zustand (Zugriff nur synchronisiert ueber die Gruppe) */
    record Rally(double lat, double lng, String label, String setBy, long setAt, Double km, Double offKm) {}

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
        final Long organizerId;
        List<List<Double>> line;
        double[] lineKm;
        final Map<Long, Rider> riders = new LinkedHashMap<>();
        final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();
        long lastActivity = System.currentTimeMillis();
        Rally rally;
        Notice notice;
        /** Sichere Halte entlang der Route (Overpass, einmal pro Route geladen); null = noch nicht geladen */
        List<PoiService.Poi> routePois;
        boolean routePoisLoading;
        long routePoisLoadedAt;
        /** Ohne Route: Halte rund um den Gruppenmittelpunkt, pro Kartenkachel (0,1 Grad) */
        final Map<String, List<PoiService.Poi>> areaPois = new HashMap<>();
        final Set<String> areaPoisLoading = new HashSet<>();

        Group(Long rideId, Long organizerId, List<List<Double>> line) {
            this.rideId = rideId;
            this.organizerId = organizerId;
            this.line = line;
            this.lineKm = GeoUtils.cumulativeKm(line);
        }

        boolean hasRoute() {
            return line.size() >= 2;
        }
    }

    /** Sammelpunkt-Name: so lang darf er sein */
    static final int MAX_RALLY_LABEL = 80;
    /** Ohne bekannte Geschwindigkeit (oder im Stand) wird mit diesem Tempo gerechnet */
    static final double ASSUMED_SPEED_KMH = 50;
    /** Luftlinie -> Strasse: grober Umwegfaktor, wenn der Sammelpunkt nicht auf der Route liegt */
    static final double DETOUR_FACTOR = 1.3;
    /** Vorschlag frühestens so weit vor der Spitze (man muss ja noch sicher hinkommen) ... */
    static final double SUGGEST_MIN_AHEAD_KM = 1.0;
    /** ... und hoechstens so weit */
    static final double SUGGEST_MAX_AHEAD_KM = 25.0;
    /** Ohne Route: Halte in diesem Umkreis um die Gruppe */
    static final double SUGGEST_AREA_KM = 8.0;
    private static final Set<String> SAFE_STOPS = Set.of("fuel", "services", "rest_area");
    private static final long POI_RETRY_MS = 3 * 60_000;

    private final Map<Long, Group> groups = new ConcurrentHashMap<>();
    private final RideRepository rideRepository;
    private final RideParticipantRepository participantRepository;
    private final PoiService poiService;
    private final PushService pushService;
    private final ObjectMapper mapper = new ObjectMapper();
    private final java.util.concurrent.ExecutorService poiLoader = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
    private final java.util.concurrent.atomic.AtomicLong noticeIds = new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());

    public LiveRideService(RideRepository rideRepository, RideParticipantRepository participantRepository,
                           PoiService poiService, PushService pushService) {
        this.rideRepository = rideRepository;
        this.participantRepository = participantRepository;
        this.poiService = poiService;
        this.pushService = pushService;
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
        Group group = groups.computeIfAbsent(rideId, id -> new Group(id, loadOrganizer(id), loadLine(id)));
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

    /**
     * Sammelpunkt setzen ("Wir warten hier"). Nur der Tourguide (wer die Ausfahrt angelegt hat) darf das.
     *
     * @return false, wenn der Fahrer das nicht darf oder die Position ungueltig ist
     */
    public boolean setRally(Long rideId, Long userId, double lat, double lng, String label) {
        if (!Double.isFinite(lat) || !Double.isFinite(lng) || Math.abs(lat) > 90 || Math.abs(lng) > 180) return false;
        Group group = groups.get(rideId);
        if (group == null || !Objects.equals(group.organizerId, userId)) return false;

        String clean = label == null ? "" : label.strip().replaceAll("\\s+", " ");
        if (clean.length() > MAX_RALLY_LABEL) clean = clean.substring(0, MAX_RALLY_LABEL);
        synchronized (group) {
            Rider setter = group.riders.get(userId);
            Double km = null;
            Double offKm = null;
            if (group.hasRoute()) {
                double[] progress = progressOnRoute(group.line, group.lineKm, lat, lng, null);
                km = progress[0];
                offKm = progress[1];
            }
            group.rally = new Rally(lat, lng, clean.isEmpty() ? "Sammelpunkt" : clean,
                    setter != null ? setter.username : null, System.currentTimeMillis(), km, offKm);
            group.lastActivity = System.currentTimeMillis();
        }
        broadcast(group);
        return true;
    }

    public boolean clearRally(Long rideId, Long userId) {
        Group group = groups.get(rideId);
        if (group == null || !Objects.equals(group.organizerId, userId)) return false;
        synchronized (group) {
            group.rally = null;
        }
        broadcast(group);
        return true;
    }

    // ---------- Durchsagen des Organisators ----------

    /**
     * Durchsage an die ganze Gruppe. Nur der Organisator darf das. Wer die Live-Karte gerade nicht offen hat,
     * bekommt sie zusaetzlich als Push-Meldung.
     *
     * @return die Durchsage oder null, wenn der Fahrer das nicht darf bzw. die Eingabe ungueltig ist
     */
    public NoticeView sendNotice(Long rideId, Long userId, String kind, String text) {
        NoticeType type = kind == null ? null : NOTICE_TYPES.get(kind);
        if (type == null) return null;
        Group group = groups.get(rideId);
        if (group == null || !Objects.equals(group.organizerId, userId)) return null;

        String clean = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        if (clean.length() > MAX_NOTICE_TEXT) clean = clean.substring(0, MAX_NOTICE_TEXT);
        if ("custom".equals(kind) && clean.isEmpty()) return null;

        NoticeView view;
        Set<Long> activeIds = new HashSet<>();
        synchronized (group) {
            long now = System.currentTimeMillis();
            if (group.notice != null && now - group.notice.at() < NOTICE_MIN_INTERVAL_MS) return null;
            Rider sender = group.riders.get(userId);
            Set<Long> acks = new LinkedHashSet<>();
            acks.add(userId); // der Organisator hat sie ja selbst geschickt
            group.notice = new Notice(noticeIds.incrementAndGet(), kind, clean.isEmpty() ? null : clean,
                    sender != null ? sender.username : null, now, acks);
            group.lastActivity = now;
            view = noticeView(group.notice);
            for (Rider r : group.riders.values()) {
                if (r.connections > 0 && now - r.updatedAt <= PUSH_SKIP_ACTIVE_MS) activeIds.add(r.userId);
            }
        }
        broadcast(group);
        pushNotice(rideId, userId, activeIds, view);
        return view;
    }

    /** Fahrer hat die Durchsage gelesen ("Verstanden") */
    public boolean ackNotice(Long rideId, Long userId, long noticeId) {
        Group group = groups.get(rideId);
        if (group == null) return false;
        synchronized (group) {
            Notice notice = group.notice;
            if (notice == null || notice.id() != noticeId || !group.riders.containsKey(userId)) return false;
            if (!notice.acks().add(userId)) return true;
        }
        broadcast(group);
        return true;
    }

    public boolean clearNotice(Long rideId, Long userId) {
        Group group = groups.get(rideId);
        if (group == null || !Objects.equals(group.organizerId, userId)) return false;
        synchronized (group) {
            group.notice = null;
        }
        broadcast(group);
        return true;
    }

    static NoticeView noticeView(Notice notice) {
        NoticeType type = NOTICE_TYPES.get(notice.kind());
        boolean custom = "custom".equals(notice.kind());
        return new NoticeView(notice.id(), notice.kind(), type.icon(),
                custom ? notice.text() : type.title(), custom ? null : notice.text(),
                type.level(), notice.from(), notice.at(), List.copyOf(notice.acks()));
    }

    /** Push an alle, die mitfahren, aber die Live-Karte gerade nicht im Vordergrund haben */
    private void pushNotice(Long rideId, Long senderId, Set<Long> activeIds, NoticeView notice) {
        poiLoader.submit(() -> {
            try {
                Set<Long> recipients = new LinkedHashSet<>();
                Long organizerId = loadOrganizer(rideId);
                if (organizerId != null) recipients.add(organizerId);
                participantRepository.findByRideIdOrderByUpdatedAtAsc(rideId).stream()
                        .filter(p -> p.getStatus() == Status.YES || p.getStatus() == Status.MAYBE)
                        .forEach(p -> recipients.add(p.getUser().getId()));
                recipients.remove(senderId);
                recipients.removeAll(activeIds);
                if (recipients.isEmpty()) return;

                String body = notice.text() != null ? notice.text() : "";
                if (notice.from() != null) body = body.isEmpty() ? "von " + notice.from() : body + " – " + notice.from();
                pushService.sendToUsers(recipients, new PushService.Message(
                        notice.icon() + " " + notice.title(), body,
                        "/app/live.html?ride=" + rideId, "live-notice-" + rideId), true);
            } catch (Exception e) {
                log.info("Durchsage-Push fuer Ausfahrt {} fehlgeschlagen: {}", rideId, e.getMessage());
            }
        });
    }

    /** Route der Ausfahrt wurde geaendert: neue Strecke verwenden, Fortschritt neu bestimmen. */
    public void routeChanged(Long rideId) {
        Group group = groups.get(rideId);
        if (group == null) return;
        List<List<Double>> line = loadLine(rideId);
        synchronized (group) {
            group.line = line;
            group.lineKm = GeoUtils.cumulativeKm(line);
            group.routePois = null;
            group.routePoisLoading = false;
            if (group.rally != null) {
                Rally r = group.rally;
                double[] progress = group.hasRoute() ? progressOnRoute(group.line, group.lineKm, r.lat(), r.lng(), null) : null;
                group.rally = new Rally(r.lat(), r.lng(), r.label(), r.setBy(), r.setAt(),
                        progress == null ? null : progress[0], progress == null ? null : progress[1]);
            }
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
                session.close(CloseStatus.NORMAL.withReason("Ausfahrt gelöscht"));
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
            long now = System.currentTimeMillis();
            List<RiderView> riders = evaluate(group.riders.values(), group.hasRoute(), now, group.rally);
            Rally r = group.rally;
            RallyView rally = r == null ? null : new RallyView(r.lat(), r.lng(), r.label(), r.setBy(), r.setAt(),
                    r.offKm() != null && r.offKm() <= OFF_ROUTE_KM ? r.km() : null);
            SuggestionView suggestion = r == null && riders.stream().anyMatch(v -> "dropped".equals(v.status()))
                    ? suggestStop(group, riders) : null;
            if (group.notice != null && now - group.notice.at() > NOTICE_TTL_MS) group.notice = null;
            NoticeView notice = group.notice == null ? null : noticeView(group.notice);
            Snapshot snapshot = new Snapshot("riders", now, group.rideId, group.hasRoute(),
                    group.hasRoute() ? group.lineKm[group.lineKm.length - 1] : 0,
                    group.organizerId, rally, suggestion, riders, notice);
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
        return evaluate(riders, hasRoute, now, null);
    }

    static List<RiderView> evaluate(Collection<Rider> riders, boolean hasRoute, long now, Rally rally) {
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

            Double rallyKm = null;
            Double eta = null;
            if (rally != null && r.lat != null && !"offline".equals(status)) {
                rallyKm = distanceToRally(r, rally, hasRoute);
                eta = etaMinutes(rallyKm, r.speedKmh);
            }

            views.add(new RiderView(r.userId, r.username, r.lat, r.lng, r.speedKmh, r.heading, r.accuracy,
                    r.updatedAt, r.connections > 0, r.km, r.offKm, gap, status, rallyKm, eta));
        }
        return views;
    }

    /**
     * Strecke bis zum Sammelpunkt: entlang der Route, wenn Fahrer und Punkt auf ihr liegen und der Punkt
     * voraus ist, sonst Luftlinie mal Umwegfaktor.
     */
    static double distanceToRally(Rider r, Rally rally, boolean hasRoute) {
        double straight = GeoUtils.distanceKm(r.lat, r.lng, rally.lat(), rally.lng());
        if (hasRoute && rally.km() != null && rally.offKm() != null && rally.offKm() <= OFF_ROUTE_KM
                && r.km != null && r.offKm != null && r.offKm <= OFF_ROUTE_KM && rally.km() >= r.km - 0.2) {
            return Math.max(straight, rally.km() - r.km);
        }
        return straight < 0.2 ? straight : straight * DETOUR_FACTOR;
    }

    /** Minuten bis zum Sammelpunkt; unter 150 m gilt man als angekommen (0) */
    static double etaMinutes(double distanceKm, Double speedKmh) {
        if (distanceKm < 0.15) return 0;
        double speed = speedKmh != null && speedKmh >= 25 ? speedKmh : ASSUMED_SPEED_KMH;
        return Math.max(1, Math.round(distanceKm / speed * 60));
    }

    // ---------- Vorschlag "sicherer Halt" ----------

    /**
     * Naechster sicherer Halt vor der Spitze, an dem die Gruppe auf Abgehaengte warten kann.
     * Die Halte werden bei Bedarf im Hintergrund geladen; bis dahin gibt es keinen Vorschlag (null).
     * Muss innerhalb synchronized(group) aufgerufen werden.
     */
    private SuggestionView suggestStop(Group group, List<RiderView> riders) {
        List<RiderView> placed = riders.stream()
                .filter(v -> v.lat() != null && List.of("lead", "ok", "dropped").contains(v.status())).toList();
        if (placed.isEmpty()) return null;

        if (group.hasRoute()) {
            Double leaderKm = placed.stream().filter(v -> !"dropped".equals(v.status()) && v.km() != null)
                    .map(RiderView::km).max(Double::compare).orElse(null);
            if (leaderKm == null) return null;
            // Overpass war nicht erreichbar (leere Liste): nach ein paar Minuten nochmal versuchen
            if (group.routePois != null && group.routePois.isEmpty()
                    && System.currentTimeMillis() - group.routePoisLoadedAt > POI_RETRY_MS) {
                group.routePois = null;
            }
            if (group.routePois == null) {
                loadRoutePois(group);
                return null;
            }
            return pickAhead(group.routePois, leaderKm);
        }

        double[] center = {
                median(placed.stream().mapToDouble(RiderView::lat).sorted().toArray()),
                median(placed.stream().mapToDouble(RiderView::lng).sorted().toArray())};
        // Raster von 0,1 Grad (~11 km), damit nicht jede kleine Bewegung eine neue Overpass-Abfrage ausloest
        double[] cellCenter = {Math.round(center[0] * 10) / 10.0, Math.round(center[1] * 10) / 10.0};
        String cell = String.format(Locale.ROOT, "%.1f,%.1f", cellCenter[0], cellCenter[1]);
        List<PoiService.Poi> pois = group.areaPois.get(cell);
        if (pois == null) {
            loadAreaPois(group, cell, cellCenter);
            return null;
        }
        return pickNearest(pois, center[0], center[1]);
    }

    /** Erster sicherer Halt mindestens 1 km vor der Spitze (hoechstens 25 km), aufsteigend nach km sortiert */
    static SuggestionView pickAhead(List<PoiService.Poi> pois, double leaderKm) {
        return pois.stream()
                .filter(p -> SAFE_STOPS.contains(p.type()) && p.km() != null)
                .filter(p -> p.km() >= leaderKm + SUGGEST_MIN_AHEAD_KM && p.km() <= leaderKm + SUGGEST_MAX_AHEAD_KM)
                .min(Comparator.comparingDouble(PoiService.Poi::km))
                .map(p -> new SuggestionView(p.type(), p.name(), p.lat(), p.lng(), p.km(),
                        Math.round((p.km() - leaderKm) * 10) / 10.0))
                .orElse(null);
    }

    static SuggestionView pickNearest(List<PoiService.Poi> pois, double lat, double lng) {
        return pois.stream()
                .filter(p -> SAFE_STOPS.contains(p.type()))
                .map(p -> Map.entry(p, GeoUtils.distanceKm(lat, lng, p.lat(), p.lng())))
                .filter(e -> e.getValue() <= SUGGEST_AREA_KM)
                .min(Map.Entry.comparingByValue())
                .map(e -> new SuggestionView(e.getKey().type(), e.getKey().name(), e.getKey().lat(), e.getKey().lng(),
                        null, Math.round(e.getValue() * 10) / 10.0))
                .orElse(null);
    }

    private void loadRoutePois(Group group) {
        if (group.routePoisLoading) return;
        group.routePoisLoading = true;
        List<List<Double>> line = group.line;
        poiLoader.submit(() -> {
            List<PoiService.Poi> pois = null;
            try {
                PoiService.PoiResult result = poiService.alongRoute(line);
                if (result.available()) pois = result.pois();
            } catch (Exception e) {
                log.info("Halte entlang der Route nicht ladbar: {}", e.getMessage());
            }
            synchronized (group) {
                group.routePoisLoading = false;
                // Route inzwischen geaendert? Dann gilt das Ergebnis nicht mehr
                if (group.line != line) return;
                // Nicht erreichbar: leere Liste, damit nicht bei jeder Position erneut gefragt wird
                group.routePois = pois != null ? pois : List.of();
                group.routePoisLoadedAt = System.currentTimeMillis();
            }
            broadcast(group);
        });
    }

    private void loadAreaPois(Group group, String cell, double[] center) {
        if (!group.areaPoisLoading.add(cell)) return;
        // Zellmitte +- (Umkreis + halbe Zelle), damit jeder Punkt der Zelle seinen ganzen Umkreis abgedeckt hat
        double reachKm = SUGGEST_AREA_KM + 6;
        double dLat = reachKm / 111.0;
        double dLng = reachKm / (111.0 * Math.cos(Math.toRadians(center[0])));
        poiLoader.submit(() -> {
            List<PoiService.Poi> pois = List.of();
            try {
                PoiService.PoiResult result = poiService.inArea(center[0] - dLat, center[1] - dLng, center[0] + dLat, center[1] + dLng);
                if (result.available()) pois = result.pois();
            } catch (Exception e) {
                log.info("Halte in der Umgebung nicht ladbar: {}", e.getMessage());
            }
            synchronized (group) {
                group.areaPoisLoading.remove(cell);
                if (group.areaPois.size() > 50) group.areaPois.clear();
                group.areaPois.put(cell, pois);
            }
            broadcast(group);
        });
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

    private Long loadOrganizer(Long rideId) {
        return rideRepository.findById(rideId).map(r -> r.getOrganizer().getId()).orElse(null);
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
