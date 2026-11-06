package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.RideComment;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.RideCommentRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;

/** Kommentare/Chat zu einer Ausfahrt. Neue Nachrichten gehen per Push an alle, die (vielleicht) mitfahren. */
@Service
public class RideCommentService {

    static final int MAX_LENGTH = 1000;

    /** createdAt in Unix-Millisekunden; mayDelete = eigene Nachricht oder eigene Ausfahrt */
    public record CommentView(Long id, Long userId, String username, String text, long createdAt,
                              boolean mine, boolean mayDelete) {}

    private final RideCommentRepository commentRepository;
    private final RideService rideService;
    private final CurrentUserService currentUserService;
    private final PushService pushService;

    public RideCommentService(RideCommentRepository commentRepository, RideService rideService,
                              CurrentUserService currentUserService, PushService pushService) {
        this.commentRepository = commentRepository;
        this.rideService = rideService;
        this.currentUserService = currentUserService;
        this.pushService = pushService;
    }

    @Transactional(readOnly = true)
    public List<CommentView> list(Long rideId) {
        Ride ride = rideService.find(rideId);
        User me = currentUserService.getCurrentUser();
        return commentRepository.findByRideIdOrderByCreatedAtAsc(ride.getId()).stream()
                .map(c -> toView(c, ride, me)).toList();
    }

    @Transactional
    public CommentView add(Long rideId, String text) {
        String clean = text == null ? "" : text.strip();
        if (clean.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Die Nachricht ist leer.");
        }
        if (clean.length() > MAX_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Die Nachricht ist zu lang (max. " + MAX_LENGTH + " Zeichen).");
        }
        Ride ride = rideService.find(rideId);
        User me = currentUserService.getCurrentUser();
        RideComment comment = commentRepository.save(new RideComment(ride, me, clean));

        List<Long> recipients = rideService.notifiedUserIds(ride.getId()).stream()
                .filter(id -> !Objects.equals(id, me.getId())).toList();
        String preview = clean.length() > 140 ? clean.substring(0, 137) + "…" : clean;
        pushService.sendToUsers(recipients, new PushService.Message(
                "💬 " + ride.getTitle(), me.getUsername() + ": " + preview,
                "/app/rides.html?ride=" + ride.getId() + "#comments", "ride-comments-" + ride.getId()));

        return toView(comment, ride, me);
    }

    @Transactional
    public void delete(Long rideId, Long commentId) {
        Ride ride = rideService.find(rideId);
        User me = currentUserService.getCurrentUser();
        RideComment comment = commentRepository.findById(commentId)
                .filter(c -> Objects.equals(c.getRide().getId(), ride.getId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kommentar nicht gefunden."));
        if (!mayDelete(comment, ride, me)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Nur eigene Kommentare (oder in der eigenen Ausfahrt) loeschbar.");
        }
        commentRepository.delete(comment);
    }

    private static boolean mayDelete(RideComment comment, Ride ride, User me) {
        return Objects.equals(comment.getUser().getId(), me.getId())
                || Objects.equals(ride.getOrganizer().getId(), me.getId());
    }

    private static CommentView toView(RideComment c, Ride ride, User me) {
        return new CommentView(c.getId(), c.getUser().getId(), c.getUser().getUsername(), c.getText(),
                c.getCreatedAt().toEpochMilli(), Objects.equals(c.getUser().getId(), me.getId()), mayDelete(c, ride, me));
    }
}
