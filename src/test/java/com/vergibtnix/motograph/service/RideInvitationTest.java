package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.RideInvitation;
import com.vergibtnix.motograph.model.RideParticipant;
import com.vergibtnix.motograph.model.RideParticipant.Status;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Organisator laedt Fahrer zu einer Ausfahrt ein */
class RideInvitationTest {

    private RideRepository rides;
    private RideParticipantRepository participants;
    private RideInvitationRepository invitations;
    private UserRepository users;
    private CurrentUserService current;
    private PushService push;
    private RideService service;
    private Ride ride;
    private User orga;

    private static User user(long id, String name) {
        User u = new User(name, null, null);
        ReflectionTestUtils.setField(u, "id", id);
        return u;
    }

    @BeforeEach
    void setUp() {
        rides = mock(RideRepository.class);
        participants = mock(RideParticipantRepository.class);
        invitations = mock(RideInvitationRepository.class);
        users = mock(UserRepository.class);
        current = mock(CurrentUserService.class);
        push = mock(PushService.class);
        service = new RideService(rides, participants, invitations, users, mock(RouteRepository.class),
                mock(RideCommentRepository.class), current, mock(LiveRideService.class), push,
                mock(ClubRepository.class), mock(ClubMemberRepository.class), mock(TripRepository.class), "Europe/Berlin");

        orga = user(1L, "orga");
        ride = new Ride();
        ReflectionTestUtils.setField(ride, "id", 10L);
        ride.setTitle("Alpenrunde");
        ride.setOrganizer(orga);
        ride.setStartsAt(Instant.now().plus(2, ChronoUnit.DAYS));
        when(rides.findById(10L)).thenReturn(Optional.of(ride));
        when(current.getCurrentUser()).thenReturn(orga);
        for (long id = 1; id <= 5; id++) when(users.findById(id)).thenReturn(Optional.of(user(id, "u" + id)));
    }

    @SuppressWarnings("unchecked")
    @Test
    void invitesOnlyThoseWhoAreNotAlreadyComing() {
        RideParticipant declined = new RideParticipant(ride, user(4L, "u4"), Status.NO);
        when(participants.findByRideIdAndUserId(10L, 2L)).thenReturn(Optional.of(new RideParticipant(ride, user(2L, "u2"), Status.YES)));
        when(participants.findByRideIdAndUserId(10L, 4L)).thenReturn(Optional.of(declined));
        when(invitations.existsByRideIdAndUserId(10L, 3L)).thenReturn(true);

        // 1 = Organisator selbst, 2 = schon dabei, 3 = schon eingeladen, 4 = hatte abgesagt, 5 = neu, 99 = gibt es nicht
        service.invite(10L, List.of(1L, 2L, 3L, 4L, 5L, 5L, 99L));

        ArgumentCaptor<RideInvitation> saved = ArgumentCaptor.forClass(RideInvitation.class);
        verify(invitations, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(i -> i.getUser().getId()).containsExactly(4L, 5L);
        verify(participants).delete(declined);

        ArgumentCaptor<Collection<Long>> recipients = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<PushService.Message> message = ArgumentCaptor.forClass(PushService.Message.class);
        verify(push).sendToUsers(recipients.capture(), message.capture());
        assertThat(recipients.getValue()).containsExactly(4L, 5L);
        assertThat(message.getValue().title()).contains("Alpenrunde");
        assertThat(message.getValue().url()).isEqualTo("/app/rides.html?ride=10");
    }

    @Test
    void onlyOrganizerMayInvite() {
        when(current.getCurrentUser()).thenReturn(user(2L, "u2"));
        assertThatThrownBy(() -> service.invite(10L, List.of(5L))).isInstanceOf(ResponseStatusException.class);
        verify(invitations, never()).save(any());
    }

    @Test
    void openInvitationsShowUpUntilAnswered() {
        when(invitations.findByRideIdOrderByCreatedAtAsc(10L)).thenReturn(List.of(
                new RideInvitation(ride, user(3L, "u3")), new RideInvitation(ride, user(5L, "u5"))));
        when(participants.findByRideIdOrderByUpdatedAtAsc(10L)).thenReturn(List.of(
                new RideParticipant(ride, user(5L, "u5"), Status.MAYBE)));

        var view = service.get(10L);
        assertThat(view.invited()).extracting(RideService.Person::username).containsExactly("u3");
        assertThat(view.invitedMe()).isFalse();

        when(current.getCurrentUser()).thenReturn(user(3L, "u3"));
        assertThat(service.get(10L).invitedMe()).isTrue();
    }
}
