package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.MapPresenceSettings;
import com.vergibtnix.motograph.model.MapPresenceSettings.Visibility;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.MapPresenceSettingsRepository;
import com.vergibtnix.motograph.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * "Wer ist gerade unterwegs?" auf der Karte (wie bei Waze): Fahrer, die eingewilligt haben, melden ihren Standort,
 * solange sie die Karte offen haben. Andere sehen ihn nur, wenn die Freigabe sie einschliesst.
 * <p>
 * Standorte liegen nur im Speicher und verfallen nach {@link #STALE_MS}; gespeichert wird nur die Einwilligung.
 * Gegenseitig: wer selbst unsichtbar ist, sieht auch niemanden.
 */
@Service
public class MapPresenceService {

    /** Ohne neue Position so lange noch anzeigen (Funkloch, Tunnel) */
    static final long STALE_MS = 5 * 60_000;
    /** Schneller nimmt der Server keine Positionen an */
    static final long MIN_INTERVAL_MS = 3_000;
    static final int MAX_ALLOWED = 500;

    public record SettingsView(boolean decided, boolean sharing, Visibility visibility, List<Long> allowedUserIds) {}

    public record SettingsRequest(Boolean sharing, Visibility visibility, List<Long> allowedUserIds) {}

    public record PositionRequest(Double lat, Double lng, Double heading, Double speedKmh, Double accuracy) {}

    public record Person(Long id, String username) {}

    /** ageMs = wie alt die Position ist */
    public record RiderOnMap(Long userId, String username, double lat, double lng, Double heading, Double speedKmh,
                             long updatedAt, long ageMs) {}

    /** sharing = false: man ist selbst unsichtbar und sieht deshalb niemanden */
    public record MapView(boolean sharing, long serverTime, List<RiderOnMap> riders) {}

    record Position(Long userId, String username, double lat, double lng, Double heading, Double speedKmh, long updatedAt) {}

    /** Unveraenderliche Kopie der Einstellungen fuer schnelle Pruefungen ohne Datenbank */
    record Rule(boolean sharing, Visibility visibility, Set<Long> allowed) {
        boolean visibleTo(Long owner, Long viewer) {
            if (!sharing || viewer == null || viewer.equals(owner)) return false;
            return visibility == Visibility.ALL || allowed.contains(viewer);
        }
    }

    private final Map<Long, Position> positions = new ConcurrentHashMap<>();
    private final Map<Long, Rule> rules = new ConcurrentHashMap<>();
    private final MapPresenceSettingsRepository settingsRepository;
    private final UserRepository userRepository;
    private final CurrentUserService currentUserService;

    public MapPresenceService(MapPresenceSettingsRepository settingsRepository, UserRepository userRepository,
                              CurrentUserService currentUserService) {
        this.settingsRepository = settingsRepository;
        this.userRepository = userRepository;
        this.currentUserService = currentUserService;
    }

    // ---------- Einstellungen ----------

    @Transactional(readOnly = true)
    public SettingsView settings() {
        User me = currentUserService.getCurrentUser();
        return settingsRepository.findById(me.getId())
                .map(MapPresenceService::toView)
                .orElse(new SettingsView(false, false, Visibility.ALL, List.of()));
    }

    @Transactional
    public SettingsView save(SettingsRequest request) {
        if (request == null || request.sharing() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bitte angeben, ob du sichtbar sein willst.");
        }
        User me = currentUserService.getCurrentUser();
        Visibility visibility = request.visibility() == null ? Visibility.ALL : request.visibility();

        Set<Long> allowed = new HashSet<>();
        if (request.allowedUserIds() != null) {
            if (request.allowedUserIds().size() > MAX_ALLOWED) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Zu viele Fahrer ausgewaehlt.");
            }
            // nur echte, andere Fahrer
            Set<Long> wanted = request.allowedUserIds().stream().filter(Objects::nonNull)
                    .filter(id -> !id.equals(me.getId())).collect(Collectors.toSet());
            userRepository.findAllById(wanted).forEach(u -> allowed.add(u.getId()));
        }
        if (Boolean.TRUE.equals(request.sharing()) && visibility == Visibility.SELECTED && allowed.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bitte mindestens einen Fahrer auswaehlen, der dich sehen darf.");
        }

        MapPresenceSettings settings = settingsRepository.findById(me.getId()).orElseGet(() -> new MapPresenceSettings(me.getId()));
        settings.setSharing(request.sharing());
        settings.setVisibility(visibility);
        settings.setAllowedUserIds(allowed);
        settings.setDecidedAt(Instant.now());
        settingsRepository.save(settings);

        rules.put(me.getId(), toRule(settings));
        if (!settings.isSharing()) positions.remove(me.getId());
        return toView(settings);
    }

    /** Fuer die Auswahl "wer darf mich sehen": alle anderen Fahrer, nur Name (keine E-Mail) */
    @Transactional(readOnly = true)
    public List<Person> people() {
        User me = currentUserService.getCurrentUser();
        return userRepository.findAll().stream()
                .filter(u -> !u.getId().equals(me.getId()) && u.getUsername() != null)
                .sorted(Comparator.comparing(u -> u.getUsername().toLowerCase(Locale.ROOT)))
                .map(u -> new Person(u.getId(), u.getUsername()))
                .toList();
    }

    // ---------- Standorte ----------

    /** @return false, wenn man nicht eingewilligt hat (Position wird dann verworfen) */
    public boolean report(PositionRequest p) {
        if (p == null || p.lat() == null || p.lng() == null || !Double.isFinite(p.lat()) || !Double.isFinite(p.lng())
                || Math.abs(p.lat()) > 90 || Math.abs(p.lng()) > 180) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungueltige Position.");
        }
        User me = currentUserService.getCurrentUser();
        if (!rule(me.getId()).sharing()) {
            positions.remove(me.getId());
            return false;
        }
        long now = System.currentTimeMillis();
        Position last = positions.get(me.getId());
        if (last != null && now - last.updatedAt() < MIN_INTERVAL_MS) return true;

        positions.put(me.getId(), new Position(me.getId(), me.getUsername(), p.lat(), p.lng(),
                finiteOrNull(p.heading()), finiteOrNull(p.speedKmh()), now));
        return true;
    }

    /** Karte geschlossen oder "unsichtbar": sofort verschwinden */
    public void leave() {
        positions.remove(currentUserService.getCurrentUser().getId());
    }

    public MapView visible() {
        User me = currentUserService.getCurrentUser();
        long now = System.currentTimeMillis();
        if (!rule(me.getId()).sharing()) {
            return new MapView(false, now, List.of());
        }
        return new MapView(true, now, visibleFor(me.getId(), positions.values(), this::rule, now));
    }

    /** Wer fuer viewer sichtbar ist (ohne Seiteneffekte, testbar) */
    static List<RiderOnMap> visibleFor(Long viewer, Collection<Position> all, java.util.function.Function<Long, Rule> rules, long now) {
        return all.stream()
                .filter(p -> now - p.updatedAt() <= STALE_MS)
                .filter(p -> rules.apply(p.userId()).visibleTo(p.userId(), viewer))
                .sorted(Comparator.comparing(Position::username, Comparator.nullsLast(String::compareToIgnoreCase)))
                .map(p -> new RiderOnMap(p.userId(), p.username(), p.lat(), p.lng(), p.heading(), p.speedKmh(),
                        p.updatedAt(), now - p.updatedAt()))
                .toList();
    }

    /** Fahrer geloescht: Einstellungen, Freigaben und Position entfernen */
    @Transactional
    public void forgetUser(Long userId) {
        settingsRepository.removeFromAllowLists(userId);
        settingsRepository.findById(userId).ifPresent(settingsRepository::delete);
        positions.remove(userId);
        rules.clear(); // Freigabelisten anderer haben sich geaendert
    }

    @Scheduled(fixedRate = 60_000)
    public void dropStale() {
        long now = System.currentTimeMillis();
        positions.values().removeIf(p -> now - p.updatedAt() > STALE_MS);
    }

    // ---------- Hilfen ----------

    private Rule rule(Long userId) {
        return rules.computeIfAbsent(userId, id -> settingsRepository.findById(id)
                .map(MapPresenceService::toRule)
                .orElse(new Rule(false, Visibility.ALL, Set.of())));
    }

    private static Rule toRule(MapPresenceSettings s) {
        return new Rule(s.isSharing(), s.getVisibility(), Set.copyOf(s.getAllowedUserIds()));
    }

    private static SettingsView toView(MapPresenceSettings s) {
        return new SettingsView(s.getDecidedAt() != null, s.isSharing(), s.getVisibility(),
                s.getAllowedUserIds().stream().sorted().toList());
    }

    private static Double finiteOrNull(Double value) {
        return value != null && Double.isFinite(value) ? value : null;
    }
}
