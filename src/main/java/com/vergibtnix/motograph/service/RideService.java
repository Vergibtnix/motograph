package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.RideParticipant;
import com.vergibtnix.motograph.model.RideParticipant.Status;
import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.RideCommentRepository;
import com.vergibtnix.motograph.repository.RideParticipantRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Service
public class RideService {

    /** Ausfahrten gelten noch einen halben Tag nach dem Start als "kommend" (laufen ja noch). */
    private static final Duration STILL_UPCOMING = Duration.ofHours(12);

    /** startsAt = Unix-Millisekunden; meetingLat/-Lng optional (beide oder keiner) */
    public record RideRequest(String title, String description, Long startsAt,
                              String meetingPoint, Double meetingLat, Double meetingLng, Long routeId) {}

    public record Person(Long id, String username) {}

    public record Participant(Long userId, String username, Status status) {}

    public record RouteSummary(Long id, String name, double distanceKm, Double durationMin, Double curviness,
                               String waypointsJson, String geometryJson) {}

    /** startsAt in Unix-Millisekunden; myStatus = null, wenn noch nicht geantwortet */
    public record RideView(Long id, String title, String description, long startsAt,
                           String meetingPoint, Double meetingLat, Double meetingLng,
                           RouteSummary route, Person organizer, boolean mine, Status myStatus,
                           List<Participant> participants, long yesCount, long maybeCount, int liveCount,
                           long commentCount) {}

    private final RideRepository rideRepository;
    private final RideParticipantRepository participantRepository;
    private final RouteRepository routeRepository;
    private final RideCommentRepository commentRepository;
    private final CurrentUserService currentUserService;
    private final LiveRideService liveRideService;

    public RideService(RideRepository rideRepository,
                       RideParticipantRepository participantRepository,
                       RouteRepository routeRepository,
                       RideCommentRepository commentRepository,
                       CurrentUserService currentUserService,
                       LiveRideService liveRideService) {
        this.rideRepository = rideRepository;
        this.participantRepository = participantRepository;
        this.routeRepository = routeRepository;
        this.commentRepository = commentRepository;
        this.currentUserService = currentUserService;
        this.liveRideService = liveRideService;
    }

    /** Wer Erinnerungen und Kommentar-Meldungen bekommt: Zu- und Vielleicht-Sager (inkl. Organisator) */
    @Transactional(readOnly = true)
    public List<Long> notifiedUserIds(Long rideId) {
        return participantRepository.findByRideIdOrderByUpdatedAtAsc(rideId).stream()
                .filter(p -> p.getStatus() == Status.YES || p.getStatus() == Status.MAYBE)
                .map(p -> p.getUser().getId())
                .toList();
    }

    /** Fuer Kalender-Export und Kommentare: Ausfahrt laden oder 404 */
    public Ride find(Long id) {
        return rideRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Ausfahrt nicht gefunden."));
    }

    @Transactional(readOnly = true)
    public List<RideView> list(boolean past) {
        User me = currentUserService.getCurrentUser();
        Instant border = Instant.now().minus(STILL_UPCOMING);
        List<Ride> rides = past
                ? rideRepository.findByStartsAtBeforeOrderByStartsAtDesc(border)
                : rideRepository.findByStartsAtGreaterThanEqualOrderByStartsAtAsc(border);
        return rides.stream().map(r -> toView(r, me)).toList();
    }

    @Transactional(readOnly = true)
    public RideView get(Long id) {
        return toView(find(id), currentUserService.getCurrentUser());
    }

    @Transactional
    public RideView create(RideRequest request) {
        User me = currentUserService.getCurrentUser();
        Ride ride = new Ride();
        ride.setOrganizer(me);
        apply(ride, request);
        rideRepository.save(ride);
        // Wer einlaedt, faehrt mit
        participantRepository.save(new RideParticipant(ride, me, Status.YES));
        return toView(ride, me);
    }

    @Transactional
    public RideView update(Long id, RideRequest request) {
        User me = currentUserService.getCurrentUser();
        Ride ride = ownRide(id, me);
        Long previousRouteId = ride.getRoute() != null ? ride.getRoute().getId() : null;
        apply(ride, request);
        rideRepository.save(ride);
        if (!Objects.equals(previousRouteId, request.routeId())) {
            liveRideService.routeChanged(ride.getId());
        }
        return toView(ride, me);
    }

    @Transactional
    public void delete(Long id) {
        Ride ride = ownRide(id, currentUserService.getCurrentUser());
        participantRepository.deleteByRideId(ride.getId());
        commentRepository.deleteByRideId(ride.getId());
        rideRepository.delete(ride);
        liveRideService.closeGroup(ride.getId());
    }

    @Transactional
    public RideView respond(Long id, Status status) {
        if (status == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Status fehlt (YES, MAYBE oder NO).");
        }
        User me = currentUserService.getCurrentUser();
        Ride ride = find(id);
        RideParticipant participant = participantRepository.findByRideIdAndUserId(id, me.getId())
                .orElseGet(() -> new RideParticipant(ride, me, status));
        participant.setStatus(status);
        participantRepository.save(participant);
        return toView(ride, me);
    }

    private void apply(Ride ride, RideRequest request) {
        if (request.title() == null || request.title().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bitte einen Titel angeben.");
        }
        if (request.title().length() > 120) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Titel ist zu lang (max. 120 Zeichen).");
        }
        if (request.startsAt() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bitte Datum und Uhrzeit angeben.");
        }
        boolean hasLat = request.meetingLat() != null;
        if (hasLat != (request.meetingLng() != null)
                || (hasLat && (Math.abs(request.meetingLat()) > 90 || Math.abs(request.meetingLng()) > 180))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Treffpunkt-Koordinaten sind ungueltig.");
        }

        Route route = null;
        if (request.routeId() != null) {
            route = routeRepository.findById(request.routeId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Route nicht gefunden."));
        }

        ride.setTitle(request.title().trim());
        ride.setDescription(blankToNull(request.description()));
        Instant startsAt = Instant.ofEpochMilli(request.startsAt());
        if (!startsAt.equals(ride.getStartsAt())) {
            // Neuer Termin: Erinnerungen neu verschicken
            ride.setRemindedDay(false);
            ride.setRemindedHour(false);
        }
        ride.setStartsAt(startsAt);
        ride.setMeetingPoint(blankToNull(request.meetingPoint()));
        ride.setMeetingLat(request.meetingLat());
        ride.setMeetingLng(request.meetingLng());
        ride.setRoute(route);
    }

    private Ride ownRide(Long id, User me) {
        Ride ride = find(id);
        if (!Objects.equals(ride.getOrganizer().getId(), me.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Nur wer die Ausfahrt angelegt hat, darf sie aendern.");
        }
        return ride;
    }

    private RideView toView(Ride ride, User me) {
        List<RideParticipant> participants = participantRepository.findByRideIdOrderByUpdatedAtAsc(ride.getId());
        Status mine = participants.stream()
                .filter(p -> Objects.equals(p.getUser().getId(), me.getId()))
                .map(RideParticipant::getStatus)
                .findFirst().orElse(null);

        Route route = ride.getRoute();
        RouteSummary summary = route == null ? null : new RouteSummary(route.getId(), route.getName(),
                route.getDistanceKm(), route.getDurationMin(), route.getCurviness(),
                route.getWaypointsJson(), route.getGeometryJson());

        return new RideView(ride.getId(), ride.getTitle(), ride.getDescription(), ride.getStartsAt().toEpochMilli(),
                ride.getMeetingPoint(), ride.getMeetingLat(), ride.getMeetingLng(),
                summary,
                new Person(ride.getOrganizer().getId(), ride.getOrganizer().getUsername()),
                Objects.equals(ride.getOrganizer().getId(), me.getId()),
                mine,
                participants.stream().map(p -> new Participant(p.getUser().getId(), p.getUser().getUsername(), p.getStatus())).toList(),
                participants.stream().filter(p -> p.getStatus() == Status.YES).count(),
                participants.stream().filter(p -> p.getStatus() == Status.MAYBE).count(),
                liveRideService.onlineCount(ride.getId()),
                commentRepository.countByRideId(ride.getId()));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
