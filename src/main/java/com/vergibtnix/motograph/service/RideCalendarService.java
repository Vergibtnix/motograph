package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.Route;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/** Ausfahrt als iCalendar-Termin (RFC 5545) fuer Google/Apple/Outlook-Kalender. */
@Service
public class RideCalendarService {

    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    /** Ohne Route mit Fahrzeit: so lange dauert eine Ausfahrt im Kalender */
    private static final Duration DEFAULT_LENGTH = Duration.ofHours(4);
    /** Pausen, Tanken, Treffpunkt: auf die reine Fahrzeit aufschlagen */
    private static final double BREAK_FACTOR = 1.3;

    /** @param rideUrl Link zur Ausfahrt in Motograph (fuer URL und Beschreibung) */
    public String ics(Ride ride, String rideUrl) {
        Instant start = ride.getStartsAt();
        Instant end = start.plus(length(ride.getRoute()));

        StringBuilder description = new StringBuilder();
        if (ride.getDescription() != null) description.append(ride.getDescription()).append("\n\n");
        Route route = ride.getRoute();
        if (route != null) {
            description.append("Route: ").append(route.getName() == null ? "Route #" + route.getId() : route.getName())
                    .append(String.format(Locale.GERMANY, " (%.0f km", route.getDistanceKm()));
            if (route.getDurationMin() != null) {
                long minutes = Math.round(route.getDurationMin());
                description.append(String.format(Locale.GERMANY, ", ca. %d:%02d h Fahrzeit", minutes / 60, minutes % 60));
            }
            description.append(")\n");
        }
        description.append("Organisiert von ").append(ride.getOrganizer().getUsername()).append("\n").append(rideUrl);

        StringBuilder ics = new StringBuilder();
        line(ics, "BEGIN:VCALENDAR");
        line(ics, "VERSION:2.0");
        line(ics, "PRODID:-//Motograph//Ausfahrten//DE");
        line(ics, "CALSCALE:GREGORIAN");
        line(ics, "METHOD:PUBLISH");
        line(ics, "BEGIN:VEVENT");
        line(ics, "UID:ride-" + ride.getId() + "@motograph");
        line(ics, "DTSTAMP:" + UTC.format(Instant.now().truncatedTo(ChronoUnit.SECONDS)));
        line(ics, "DTSTART:" + UTC.format(start));
        line(ics, "DTEND:" + UTC.format(end));
        line(ics, "SUMMARY:" + escape("🏍 " + ride.getTitle()));
        if (ride.getMeetingPoint() != null) line(ics, "LOCATION:" + escape(ride.getMeetingPoint()));
        if (ride.getMeetingLat() != null && ride.getMeetingLng() != null) {
            line(ics, String.format(Locale.ROOT, "GEO:%.6f;%.6f", ride.getMeetingLat(), ride.getMeetingLng()));
        }
        line(ics, "DESCRIPTION:" + escape(description.toString()));
        line(ics, "URL:" + rideUrl);
        line(ics, "ORGANIZER;CN=" + param(ride.getOrganizer().getUsername()) + ":mailto:noreply@motograph.invalid");
        line(ics, "BEGIN:VALARM");
        line(ics, "ACTION:DISPLAY");
        line(ics, "DESCRIPTION:" + escape(ride.getTitle() + " startet in einer Stunde"));
        line(ics, "TRIGGER:-PT1H");
        line(ics, "END:VALARM");
        line(ics, "END:VEVENT");
        line(ics, "END:VCALENDAR");
        return ics.toString();
    }

    static Duration length(Route route) {
        if (route == null || route.getDurationMin() == null || route.getDurationMin() <= 0) return DEFAULT_LENGTH;
        long minutes = Math.round(route.getDurationMin() * BREAK_FACTOR / 15.0) * 15;
        return Duration.ofMinutes(Math.max(60, minutes));
    }

    /** Zeilen nach RFC 5545 mit CRLF und hoechstens 75 Bytes, Fortsetzung mit Leerzeichen */
    static void line(StringBuilder out, String content) {
        byte[] bytes = content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length <= 75) {
            out.append(content).append("\r\n");
            return;
        }
        int limit = 75;
        int used = 0;
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < content.length(); ) {
            int codePoint = content.codePointAt(i);
            String ch = new String(Character.toChars(codePoint));
            int size = ch.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (used + size > limit) {
                out.append(current).append("\r\n ");
                current.setLength(0);
                used = 0;
                limit = 74; // das fuehrende Leerzeichen zaehlt mit
            }
            current.append(ch);
            used += size;
            i += Character.charCount(codePoint);
        }
        out.append(current).append("\r\n");
    }

    static String escape(String text) {
        return text.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
                .replace("\r\n", "\\n").replace("\n", "\\n").replace("\r", "");
    }

    private static String param(String text) {
        return "\"" + text.replace("\"", "'") + "\"";
    }
}
