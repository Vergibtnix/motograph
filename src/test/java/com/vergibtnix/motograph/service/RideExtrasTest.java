package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.*;

/** Kalender-Export, Erinnerungs-Zeitpunkte und Push-Endpunkt-Pruefung */
class RideExtrasTest {

    private static final Instant NOW = Instant.parse("2026-06-01T08:00:00Z");

    private static Ride ride(Duration fromNow) {
        Ride ride = new Ride();
        ride.setTitle("Pässe, Seen; und mehr");
        ride.setStartsAt(NOW.plus(fromNow));
        ride.setOrganizer(new User("tourguide", "t@example.com", null));
        return ride;
    }

    // ---------- Erinnerungen ----------

    @Test
    void dayReminderInsideTheLast24Hours() {
        assertThat(RideReminderService.due(ride(Duration.ofHours(30)), NOW)).isEqualTo(RideReminderService.Kind.NONE);
        assertThat(RideReminderService.due(ride(Duration.ofHours(23)), NOW)).isEqualTo(RideReminderService.Kind.DAY);
    }

    @Test
    void hourReminderAndNoDuplicates() {
        Ride soon = ride(Duration.ofMinutes(50));
        assertThat(RideReminderService.due(soon, NOW)).isEqualTo(RideReminderService.Kind.HOUR);
        soon.setRemindedHour(true);
        assertThat(RideReminderService.due(soon, NOW)).isEqualTo(RideReminderService.Kind.NONE);

        Ride tomorrow = ride(Duration.ofHours(20));
        tomorrow.setRemindedDay(true);
        assertThat(RideReminderService.due(tomorrow, NOW)).isEqualTo(RideReminderService.Kind.NONE);
    }

    @Test
    void shortNoticeRideSkipsDayReminder() {
        assertThat(RideReminderService.due(ride(Duration.ofHours(2)), NOW)).isEqualTo(RideReminderService.Kind.NONE);
        assertThat(RideReminderService.due(ride(Duration.ofMinutes(-5)), NOW)).isEqualTo(RideReminderService.Kind.NONE);
    }

    // ---------- Kalender ----------

    @Test
    void icsContainsEscapedEventWithAlarm() {
        Ride ride = ride(Duration.ofHours(2));
        ride.setMeetingPoint("Tankstelle Gmund, Tegernseer Str. 1");
        ride.setMeetingLat(47.75);
        ride.setMeetingLng(11.73);
        Route route = new Route("Tegernsee-Runde", 120, 900, null);
        route.setDurationMin(150.0);
        ride.setRoute(route);

        String ics = new RideCalendarService().ics(ride, "https://moto.local/app/rides.html?ride=1");

        assertThat(ics).startsWith("BEGIN:VCALENDAR\r\n").endsWith("END:VCALENDAR\r\n")
                .contains("DTSTART:20260601T100000Z")
                // 150 min * 1,3 = 195 min -> auf 15 min gerundet
                .contains("DTEND:20260601T131500Z")
                .contains("SUMMARY:🏍 Pässe\\, Seen\\; und mehr")
                .contains("LOCATION:Tankstelle Gmund\\, Tegernseer Str. 1")
                .contains("GEO:47.750000;11.730000")
                .contains("TRIGGER:-PT1H");
        for (String line : ics.split("\r\n")) {
            assertThat(line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(75);
        }
    }

    @Test
    void longLinesAreFoldedWithoutBreakingUtf8() {
        StringBuilder out = new StringBuilder();
        RideCalendarService.line(out, "DESCRIPTION:" + "ä".repeat(100));
        String[] lines = out.toString().split("\r\n");
        assertThat(lines.length).isGreaterThan(1);
        assertThat(lines[1]).startsWith(" ");
        assertThat(out.toString().replace("\r\n ", "")).isEqualTo("DESCRIPTION:" + "ä".repeat(100) + "\r\n");
    }

    @Test
    void rideWithoutRouteLastsFourHours() {
        assertThat(RideCalendarService.length(null)).isEqualTo(Duration.ofHours(4));
    }

    // ---------- Push ----------

    @Test
    void onlyKnownPushServicesAreAccepted() {
        PushService.validateEndpoint("https://fcm.googleapis.com/fcm/send/abc");
        PushService.validateEndpoint("https://updates.push.services.mozilla.com/wpush/v2/abc");
        PushService.validateEndpoint("https://web.push.apple.com/QA");
        PushService.validateEndpoint("https://wns2-db5p.notify.windows.com/w/?token=x");

        for (String bad : new String[]{"http://fcm.googleapis.com/x", "https://192.168.0.1/push",
                "https://evil.com/fcm.googleapis.com", "https://fcm.googleapis.com.evil.com/x",
                "https://fcm.googleapis.com:8443/x", "file:///etc/passwd"}) {
            assertThatThrownBy(() -> PushService.validateEndpoint(bad)).as(bad).isInstanceOf(ResponseStatusException.class);
        }
    }
}
