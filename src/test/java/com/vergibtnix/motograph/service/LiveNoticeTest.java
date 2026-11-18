package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.RideParticipant;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.RideParticipantRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Durchsagen des Organisators an die Gruppe */
class LiveNoticeTest {

    private PushService push;
    private LiveRideService service;
    private WebSocketSession riderSession;

    private static User user(long id, String name) {
        User u = new User(name, null, null);
        ReflectionTestUtils.setField(u, "id", id);
        return u;
    }

    @BeforeEach
    void setUp() throws Exception {
        RideRepository rides = mock(RideRepository.class);
        RideParticipantRepository participants = mock(RideParticipantRepository.class);
        Ride ride = new Ride();
        ride.setOrganizer(user(7L, "orga"));
        when(rides.findById(1L)).thenReturn(Optional.of(ride));
        // 8 faehrt mit (live), 9 faehrt mit, hat die Karte aber nicht offen
        when(participants.findByRideIdOrderByUpdatedAtAsc(1L)).thenReturn(List.of(
                new RideParticipant(ride, user(7L, "orga"), RideParticipant.Status.YES),
                new RideParticipant(ride, user(8L, "max"), RideParticipant.Status.YES),
                new RideParticipant(ride, user(9L, "tom"), RideParticipant.Status.MAYBE)));
        push = mock(PushService.class);
        service = new LiveRideService(rides, participants, mock(PoiService.class), push);

        riderSession = mock(WebSocketSession.class);
        when(riderSession.isOpen()).thenReturn(true);
        service.join(1L, mock(WebSocketSession.class), 7L, "orga");
        service.join(1L, riderSession, 8L, "max");
        service.position(1L, 8L, 47.0, 11.0, 80.0, null, 5.0);
    }

    @Test
    void onlyOrganizerMaySendNotices() {
        assertThat(service.sendNotice(1L, 8L, "accident", null)).isNull();
        assertThat(service.sendNotice(1L, 7L, "unbekannt", null)).isNull();
        assertThat(service.sendNotice(1L, 7L, "custom", "   ")).isNull();

        LiveRideService.NoticeView notice = service.sendNotice(1L, 7L, "accident", "  nach der   Brücke ");
        assertThat(notice).isNotNull();
        assertThat(notice.title()).isEqualTo("Achtung Unfall – LANGSAM!");
        assertThat(notice.text()).isEqualTo("nach der Brücke");
        assertThat(notice.level()).isEqualTo("danger");
        assertThat(notice.from()).isEqualTo("orga");
        assertThat(notice.acks()).containsExactly(7L);

        assertThat(service.clearNotice(1L, 8L)).isFalse();
        assertThat(service.clearNotice(1L, 7L)).isTrue();
    }

    @Test
    void customNoticeUsesTextAsTitleAndTextIsCapped() {
        LiveRideService.NoticeView notice = service.sendNotice(1L, 7L, "custom", "x".repeat(300));
        assertThat(notice.title()).hasSize(LiveRideService.MAX_NOTICE_TEXT);
        assertThat(notice.text()).isNull();
    }

    @Test
    void noticeIsBroadcastAndCanBeAcknowledged() throws Exception {
        LiveRideService.NoticeView notice = service.sendNotice(1L, 7L, "rest", null);

        ArgumentCaptor<TextMessage> sent = ArgumentCaptor.forClass(TextMessage.class);
        verify(riderSession, atLeastOnce()).sendMessage(sent.capture());
        assertThat(sent.getValue().getPayload()).contains("\"notice\":{").contains("Raststätte");

        assertThat(service.ackNotice(1L, 8L, notice.id() + 1)).isFalse();
        assertThat(service.ackNotice(1L, 8L, notice.id())).isTrue();
        verify(riderSession, atLeastOnce()).sendMessage(sent.capture());
        assertThat(sent.getValue().getPayload()).contains("\"acks\":[7,8]");
    }

    @Test
    void doubleTapIsIgnored() {
        assertThat(service.sendNotice(1L, 7L, "slow", null)).isNotNull();
        assertThat(service.sendNotice(1L, 7L, "slow", null)).isNull();
    }

    @SuppressWarnings("unchecked")
    @Test
    void pushGoesOnlyToMembersWithoutOpenLiveMap() {
        service.sendNotice(1L, 7L, "stop", null);

        ArgumentCaptor<Collection<Long>> recipients = ArgumentCaptor.forClass(Collection.class);
        verify(push, timeout(2000)).sendToUsers(recipients.capture(), any(PushService.Message.class), eq(true));
        // nicht an den Organisator selbst und nicht an 8 (hat gerade eine Position geschickt)
        assertThat(recipients.getValue()).containsExactly(9L);
    }
}
