package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.repository.RideRepository;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Push-Erinnerungen fuer alle, die zu- oder vielleicht zugesagt haben:
 * am Vortag (24 h vorher) und eine Stunde vor dem Start.
 */
@Service
public class RideReminderService {

    static final Duration DAY_BEFORE = Duration.ofHours(24);
    static final Duration HOUR_BEFORE = Duration.ofHours(1);
    /** Kurzfristig angelegte Ausfahrten: keine "morgen"-Meldung, wenn eh gleich die 1-h-Erinnerung kommt */
    static final Duration DAY_MIN_LEAD = Duration.ofHours(3);

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("EEEE, HH:mm 'Uhr'", Locale.GERMANY);

    enum Kind { DAY, HOUR, NONE }

    private final RideRepository rideRepository;
    private final RideService rideService;
    private final PushService pushService;
    private final ZoneId zone;

    public RideReminderService(RideRepository rideRepository, RideService rideService, PushService pushService,
                               @org.springframework.beans.factory.annotation.Value("${motograph.timezone:Europe/Berlin}") String zone) {
        this.rideRepository = rideRepository;
        this.rideService = rideService;
        this.pushService = pushService;
        this.zone = ZoneId.of(zone);
    }

    @Scheduled(fixedRate = 60_000, initialDelay = 30_000)
    @Transactional
    public void sendDueReminders() {
        Instant now = Instant.now();
        for (Ride ride : rideRepository.findByStartsAtBetween(now, now.plus(DAY_BEFORE))) {
            Kind kind = due(ride, now);
            if (kind == Kind.NONE) continue;

            if (kind == Kind.HOUR) {
                ride.setRemindedHour(true);
                ride.setRemindedDay(true);
            } else {
                ride.setRemindedDay(true);
            }
            rideRepository.save(ride);

            List<Long> users = rideService.notifiedUserIds(ride.getId());
            String where = ride.getMeetingPoint() != null ? " · Treffpunkt: " + ride.getMeetingPoint() : "";
            String body = kind == Kind.HOUR
                    ? "Start in " + Math.max(1, Duration.between(now, ride.getStartsAt()).toMinutes()) + " min ("
                      + ride.getStartsAt().atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm")) + " Uhr)" + where
                    : TIME.format(ride.getStartsAt().atZone(zone)) + where;
            pushService.sendToUsers(users, new PushService.Message(
                    (kind == Kind.HOUR ? "⏰ " : "🏍 ") + ride.getTitle(), body,
                    "/app/rides.html?ride=" + ride.getId(), "ride-reminder-" + ride.getId()));
        }
    }

    /** Welche Erinnerung jetzt faellig ist (ohne Seiteneffekte, testbar) */
    static Kind due(Ride ride, Instant now) {
        Duration left = Duration.between(now, ride.getStartsAt());
        if (left.isNegative()) return Kind.NONE;
        if (left.compareTo(HOUR_BEFORE) <= 0) return ride.isRemindedHour() ? Kind.NONE : Kind.HOUR;
        if (left.compareTo(DAY_BEFORE) <= 0 && !ride.isRemindedDay()) {
            // Neu angelegt fuer in 2 Stunden: nicht doppelt nerven, die 1-h-Erinnerung reicht
            if (left.compareTo(DAY_MIN_LEAD) < 0) return Kind.NONE;
            return Kind.DAY;
        }
        return Kind.NONE;
    }
}
