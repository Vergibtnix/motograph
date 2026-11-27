package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Club;
import com.vergibtnix.motograph.model.ClubMember;
import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.RideInvitation;
import com.vergibtnix.motograph.model.RideParticipant;
import com.vergibtnix.motograph.model.RideParticipant.Status;
import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.ClubMemberRepository;
import com.vergibtnix.motograph.repository.ClubRepository;
import com.vergibtnix.motograph.repository.RideCommentRepository;
import com.vergibtnix.motograph.repository.RideInvitationRepository;
import com.vergibtnix.motograph.repository.RideParticipantRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import com.vergibtnix.motograph.repository.TripRepository;
import com.vergibtnix.motograph.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Service
public class RideService {

    /** Ausfahrten gelten noch einen halben Tag nach dem Start als "kommend" (laufen ja noch). */
    private static final Duration STILL_UPCOMING = Duration.ofHours(12);

    /**
     * startsAt = Unix-Millisekunden; meetingLat/-Lng optional (beide oder keiner).
     * clubId = Club-Ausfahrt (nur fuer Mitglieder sichtbar, alle werden eingeladen), sonst null.
     */
    public record RideRequest(String title, String description, Long startsAt,
                              String meetingPoint, Double meetingLat, Double meetingLng, Long routeId, Long clubId) {

        public RideRequest(String title, String description, Long startsAt,
                           String meetingPoint, Double meetingLat, Double meetingLng, Long routeId) {
            this(title, description, startsAt, meetingPoint, meetingLat, meetingLng, routeId, null);
        }
    }

    public record Person(Long id, String username) {}

    public record Participant(Long userId, String username, Status status) {}

    public record RouteSummary(Long id, String name, double distanceKm, Double durationMin, Double curviness,
                               String waypointsJson, String geometryJson) {}

    /**
     * startsAt in Unix-Millisekunden; myStatus = null, wenn noch nicht geantwortet.
     * invited = Eingeladene, die noch nicht geantwortet haben; invitedMe = ich bin eingeladen und habe noch nicht geantwortet.
     * clubId/clubName = Club-Ausfahrt, sonst null.
     */
    public record RideView(Long id, String title, String description, long startsAt,
                           String meetingPoint, Double meetingLat, Double meetingLng,
                           RouteSummary route, Person organizer, boolean mine, Status myStatus,
                           List<Participant> participants, long yesCount, long maybeCount, int liveCount,
                           long commentCount, List<Person> invited, boolean invitedMe,
                           Long clubId, String clubName) {}

    /** So viele Fahrer duerfen pro Anfrage eingeladen werden */
    static final int MAX_INVITES = 50;

    private final DateTimeFormatter inviteDate;

    private final RideRepository rideRepository;
    private final RideParticipantRepository participantRepository;
    private final RideInvitationRepository invitationRepository;
    private final UserRepository userRepository;
    private final RouteRepository routeRepository;
    private final RideCommentRepository commentRepository;
    private final CurrentUserService currentUserService;
    private final LiveRideService liveRideService;
    private final PushService pushService;
    private final ClubRepository clubRepository;
    private final ClubMemberRepository clubMemberRepository;
    private final TripRepository tripRepository;

    public RideService(RideRepository rideRepository,
                       RideParticipantRepository participantRepository,
                       RideInvitationRepository invitationRepository,
                       UserRepository userRepository,
                       RouteRepository routeRepository,
                       RideCommentRepository commentRepository,
                       CurrentUserService currentUserService,
                       LiveRideService liveRideService,
                       PushService pushService,
                       ClubRepository clubRepository,
                       ClubMemberRepository clubMemberRepository,
                       TripRepository tripRepository,
                       @Value("${motograph.timezone:Europe/Berlin}") String zone) {
        this.inviteDate = DateTimeFormatter.ofPattern("EEE dd.MM. 'um' HH:mm 'Uhr'", Locale.GERMANY).withZone(ZoneId.of(zone));
        this.rideRepository = rideRepository;
        this.participantRepository = participantRepository;
        this.invitationRepository = invitationRepository;
        this.userRepository = userRepository;
        this.routeRepository = routeRepository;
        this.commentRepository = commentRepository;
        this.currentUserService = currentUserService;
        this.liveRideService = liveRideService;
        this.pushService = pushService;
        this.clubRepository = clubRepository;
        this.clubMemberRepository = clubMemberRepository;
        this.tripRepository = tripRepository;
    }

    /** Wer Erinnerungen und Kommentar-Meldungen bekommt: Zu- und Vielleicht-Sager (inkl. Organisator) */
    @Transactional(readOnly = true)
    public List<Long> notifiedUserIds(Long rideId) {
        return participantRepository.findByRideIdOrderByUpdatedAtAsc(rideId).stream()
                .filter(p -> p.getStatus() == Status.YES || p.getStatus() == Status.MAYBE)
                .map(p -> p.getUser().getId())
                .toList();
    }

    /** Fuer Kalender-Export und Kommentare: Ausfahrt laden oder 404 (Club-Ausfahrten nur fuer Mitglieder) */
    public Ride find(Long id) {
        Ride ride = rideRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Ausfahrt nicht gefunden."));
        if (ride.getClub() != null) {
            User me = currentUserService.getCurrentUser();
            if (!visibleTo(ride, me, Set.copyOf(clubMemberRepository.clubIdsOf(me.getId())))) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Ausfahrt nicht gefunden.");
            }
        }
        return ride;
    }

    @Transactional(readOnly = true)
    public List<RideView> list(boolean past) {
        User me = currentUserService.getCurrentUser();
        Set<Long> myClubs = Set.copyOf(clubMemberRepository.clubIdsOf(me.getId()));
        Instant border = Instant.now().minus(STILL_UPCOMING);
        List<Ride> rides = past
                ? rideRepository.findByStartsAtBeforeOrderByStartsAtDesc(border)
                : rideRepository.findByStartsAtGreaterThanEqualOrderByStartsAtAsc(border);
        return rides.stream().filter(r -> visibleTo(r, me, myClubs)).map(r -> toView(r, me)).toList();
    }

    /** Kommende Ausfahrten eines Clubs (fuer die Club-Seite) */
    @Transactional(readOnly = true)
    public List<RideView> upcomingForClub(Long clubId) {
        User me = currentUserService.getCurrentUser();
        Instant border = Instant.now().minus(STILL_UPCOMING);
        return rideRepository.findByStartsAtGreaterThanEqualOrderByStartsAtAsc(border).stream()
                .filter(r -> r.getClub() != null && Objects.equals(r.getClub().getId(), clubId))
                .map(r -> toView(r, me)).toList();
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
        apply(ride, request, me);
        rideRepository.save(ride);
        // Wer einlaedt, faehrt mit
        participantRepository.save(new RideParticipant(ride, me, Status.YES));
        // Club-Ausfahrt: der ganze Club wird eingeladen
        if (ride.getClub() != null) {
            inviteUsers(ride, me, memberIds(ride.getClub().getId()));
        }
        return toView(ride, me);
    }

    @Transactional
    public RideView update(Long id, RideRequest request) {
        User me = currentUserService.getCurrentUser();
        Ride ride = ownRide(id, me);
        Long previousRouteId = ride.getRoute() != null ? ride.getRoute().getId() : null;
        Long previousClubId = ride.getClub() != null ? ride.getClub().getId() : null;
        apply(ride, request, me);
        rideRepository.save(ride);
        if (!Objects.equals(previousRouteId, request.routeId())) {
            liveRideService.routeChanged(ride.getId());
        }
        if (ride.getClub() != null && !Objects.equals(previousClubId, ride.getClub().getId())) {
            inviteUsers(ride, me, memberIds(ride.getClub().getId()));
        }
        return toView(ride, me);
    }

    @Transactional
    public void delete(Long id) {
        Ride ride = ownRide(id, currentUserService.getCurrentUser());
        deleteWithData(ride);
    }

    /** Ausfahrt samt Zusagen, Einladungen und Chat loeschen; aufgezeichnete Fahrten bleiben (ohne Ausfahrt) */
    @Transactional
    public void deleteWithData(Ride ride) {
        participantRepository.deleteByRideId(ride.getId());
        invitationRepository.deleteByRideId(ride.getId());
        commentRepository.deleteByRideId(ride.getId());
        tripRepository.detachRide(ride.getId());
        rideRepository.delete(ride);
        liveRideService.closeGroup(ride.getId());
    }

    /** Wird ein Club aufgeloest, verschwinden auch seine Ausfahrten (sie waren ja nur fuer Mitglieder) */
    @Transactional
    public void deleteClubRides(Long clubId) {
        rideRepository.findAll().stream()
                .filter(r -> r.getClub() != null && Objects.equals(r.getClub().getId(), clubId))
                .forEach(this::deleteWithData);
    }

    /**
     * Organisator laedt Fahrer ein. Wer schon zu-/vielleicht zugesagt hat oder schon eingeladen ist,
     * wird uebersprungen; wer abgesagt hat, wird erneut gefragt. Neu Eingeladene bekommen eine Push-Meldung.
     */
    @Transactional
    public RideView invite(Long id, List<Long> userIds) {
        User me = currentUserService.getCurrentUser();
        Ride ride = ownRide(id, me);
        if (userIds == null || userIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bitte mindestens einen Fahrer auswählen.");
        }
        if (userIds.size() > MAX_INVITES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Höchstens " + MAX_INVITES + " Fahrer auf einmal.");
        }
        checkNotOver(ride);
        inviteUsers(ride, me, userIds);
        return toView(ride, me);
    }

    /** Organisator laedt alle Mitglieder eines seiner Clubs ein */
    @Transactional
    public RideView inviteClub(Long id, Long clubId) {
        User me = currentUserService.getCurrentUser();
        Ride ride = ownRide(id, me);
        if (clubId == null || !clubMemberRepository.existsByClubIdAndUserId(clubId, me.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Du bist nicht Mitglied dieses Clubs.");
        }
        checkNotOver(ride);
        inviteUsers(ride, me, memberIds(clubId));
        return toView(ride, me);
    }

    /** Organisator nimmt eine offene Einladung zurueck */
    @Transactional
    public RideView uninvite(Long id, Long userId) {
        User me = currentUserService.getCurrentUser();
        Ride ride = ownRide(id, me);
        invitationRepository.deleteByRideIdAndUserId(id, userId);
        return toView(ride, me);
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

    private void checkNotOver(Ride ride) {
        if (ride.getStartsAt().isBefore(Instant.now().minus(STILL_UPCOMING))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Die Ausfahrt ist schon vorbei.");
        }
    }

    private List<Long> memberIds(Long clubId) {
        return clubMemberRepository.findByClubIdOrderByJoinedAtAsc(clubId).stream()
                .map(ClubMember::getUser).map(User::getId).toList();
    }

    private void inviteUsers(Ride ride, User me, List<Long> userIds) {
        Long id = ride.getId();
        List<Long> fresh = new ArrayList<>();
        for (Long userId : new LinkedHashSet<>(userIds)) {
            if (userId == null || Objects.equals(userId, me.getId())) continue;
            User user = userRepository.findById(userId).orElse(null);
            if (user == null) continue;
            RideParticipant participant = participantRepository.findByRideIdAndUserId(id, userId).orElse(null);
            if (participant != null && participant.getStatus() != Status.NO) continue;
            if (participant != null) {
                // Hat abgesagt: Absage zuruecknehmen, damit die Einladung wieder offen ist
                participantRepository.delete(participant);
                invitationRepository.deleteByRideIdAndUserId(id, userId);
                invitationRepository.flush();
            } else if (invitationRepository.existsByRideIdAndUserId(id, userId)) {
                continue;
            }
            invitationRepository.save(new RideInvitation(ride, user));
            fresh.add(userId);
        }

        if (!fresh.isEmpty()) {
            String club = ride.getClub() != null ? " (" + ride.getClub().getName() + ")" : "";
            pushService.sendToUsers(fresh, new PushService.Message(
                    "✉ Einladung: " + ride.getTitle(),
                    me.getUsername() + club + " lädt dich zur Ausfahrt am " + inviteDate.format(ride.getStartsAt()) + " ein. Bist du dabei?",
                    "/app/rides.html?ride=" + ride.getId(), "ride-invite-" + ride.getId()));
        }
    }

    private void apply(Ride ride, RideRequest request, User me) {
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
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Treffpunkt-Koordinaten sind ungültig.");
        }

        Route route = null;
        if (request.routeId() != null) {
            route = routeRepository.findById(request.routeId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Route nicht gefunden."));
        }

        Club club = null;
        if (request.clubId() != null) {
            club = clubRepository.findById(request.clubId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Club nicht gefunden."));
            if (!clubMemberRepository.existsByClubIdAndUserId(club.getId(), me.getId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Club-Ausfahrten können nur Mitglieder anlegen.");
            }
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
        ride.setClub(club);
    }

    private Ride ownRide(Long id, User me) {
        Ride ride = find(id);
        if (!Objects.equals(ride.getOrganizer().getId(), me.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Nur wer die Ausfahrt angelegt hat, darf sie ändern.");
        }
        return ride;
    }

    /** Offene Ausfahrten sieht jeder; Club-Ausfahrten nur Mitglieder (und wer sie angelegt hat) */
    static boolean visibleTo(Ride ride, User me, Set<Long> myClubIds) {
        if (ride.getClub() == null) return true;
        return myClubIds.contains(ride.getClub().getId()) || Objects.equals(ride.getOrganizer().getId(), me.getId());
    }

    private RideView toView(Ride ride, User me) {
        List<RideParticipant> participants = participantRepository.findByRideIdOrderByUpdatedAtAsc(ride.getId());
        Status mine = participants.stream()
                .filter(p -> Objects.equals(p.getUser().getId(), me.getId()))
                .map(RideParticipant::getStatus)
                .findFirst().orElse(null);

        Set<Long> answered = new HashSet<>();
        participants.forEach(p -> answered.add(p.getUser().getId()));
        List<Person> invited = invitationRepository.findByRideIdOrderByCreatedAtAsc(ride.getId()).stream()
                .filter(i -> !answered.contains(i.getUser().getId()))
                .map(i -> new Person(i.getUser().getId(), i.getUser().getUsername()))
                .toList();
        boolean invitedMe = invited.stream().anyMatch(p -> Objects.equals(p.id(), me.getId()));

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
                commentRepository.countByRideId(ride.getId()),
                invited, invitedMe,
                ride.getClub() == null ? null : ride.getClub().getId(),
                ride.getClub() == null ? null : ride.getClub().getName());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
