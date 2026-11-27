package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.model.Ride;
import com.vergibtnix.motograph.model.RideParticipant.Status;
import com.vergibtnix.motograph.service.RideCalendarService;
import com.vergibtnix.motograph.service.RideCommentService;
import com.vergibtnix.motograph.service.RideCommentService.CommentView;
import com.vergibtnix.motograph.service.RideService;
import com.vergibtnix.motograph.service.RideService.RideRequest;
import com.vergibtnix.motograph.service.RideService.RideView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/rides")
public class RideController {

    public record RsvpRequest(Status status) {}

    public record CommentRequest(String text) {}

    public record InviteRequest(List<Long> userIds) {}

    private final RideService rideService;
    private final RideCommentService commentService;
    private final RideCalendarService calendarService;

    public RideController(RideService rideService, RideCommentService commentService, RideCalendarService calendarService) {
        this.rideService = rideService;
        this.commentService = commentService;
        this.calendarService = calendarService;
    }

    /** past=true: vergangene Ausfahrten (neueste zuerst), sonst kommende (naechste zuerst) */
    @GetMapping
    public ResponseEntity<List<RideView>> list(@RequestParam(defaultValue = "false") boolean past) {
        return ResponseEntity.ok(rideService.list(past));
    }

    @GetMapping("/{id}")
    public ResponseEntity<RideView> get(@PathVariable Long id) {
        return ResponseEntity.ok(rideService.get(id));
    }

    @PostMapping
    public ResponseEntity<RideView> create(@RequestBody RideRequest request) {
        return ResponseEntity.ok(rideService.create(request));
    }

    @PutMapping("/{id}")
    public ResponseEntity<RideView> update(@PathVariable Long id, @RequestBody RideRequest request) {
        return ResponseEntity.ok(rideService.update(id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        rideService.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/{id}/rsvp")
    public ResponseEntity<RideView> rsvp(@PathVariable Long id, @RequestBody RsvpRequest request) {
        return ResponseEntity.ok(rideService.respond(id, request.status()));
    }

    // ---------- Einladungen (nur Organisator) ----------

    @PostMapping("/{id}/invitations")
    public ResponseEntity<RideView> invite(@PathVariable Long id, @RequestBody InviteRequest request) {
        return ResponseEntity.ok(rideService.invite(id, request.userIds()));
    }

    /** Alle Mitglieder eines Clubs einladen */
    @PostMapping("/{id}/invitations/club/{clubId}")
    public ResponseEntity<RideView> inviteClub(@PathVariable Long id, @PathVariable Long clubId) {
        return ResponseEntity.ok(rideService.inviteClub(id, clubId));
    }

    @DeleteMapping("/{id}/invitations/{userId}")
    public ResponseEntity<RideView> uninvite(@PathVariable Long id, @PathVariable Long userId) {
        return ResponseEntity.ok(rideService.uninvite(id, userId));
    }

    // ---------- Kommentare ----------

    @GetMapping("/{id}/comments")
    public ResponseEntity<List<CommentView>> comments(@PathVariable Long id) {
        return ResponseEntity.ok(commentService.list(id));
    }

    @PostMapping("/{id}/comments")
    public ResponseEntity<CommentView> addComment(@PathVariable Long id, @RequestBody CommentRequest request) {
        return ResponseEntity.ok(commentService.add(id, request.text()));
    }

    @DeleteMapping("/{id}/comments/{commentId}")
    public ResponseEntity<Void> deleteComment(@PathVariable Long id, @PathVariable Long commentId) {
        commentService.delete(id, commentId);
        return ResponseEntity.noContent().build();
    }

    // ---------- Kalender ----------

    @GetMapping("/{id}/calendar.ics")
    public ResponseEntity<String> calendar(@PathVariable Long id, HttpServletRequest request) {
        Ride ride = rideService.find(id);
        String url = ServletUriComponentsBuilder.fromContextPath(request)
                .path("/app/rides.html").queryParam("ride", id).build().toUriString();
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "calendar", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("ausfahrt-" + id + ".ics").build().toString())
                .body(calendarService.ics(ride, url));
    }
}
