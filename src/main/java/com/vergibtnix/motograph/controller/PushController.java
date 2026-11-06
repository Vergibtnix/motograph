package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.service.CurrentUserService;
import com.vergibtnix.motograph.service.PushService;
import com.vergibtnix.motograph.service.PushService.SubscribeRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/push")
public class PushController {

    public record PushInfo(String publicKey, int devices) {}

    public record UnsubscribeRequest(String endpoint) {}

    private final PushService pushService;
    private final CurrentUserService currentUserService;

    public PushController(PushService pushService, CurrentUserService currentUserService) {
        this.pushService = pushService;
        this.currentUserService = currentUserService;
    }

    @GetMapping
    public ResponseEntity<PushInfo> info() {
        return ResponseEntity.ok(new PushInfo(pushService.publicKey(), pushService.countMine()));
    }

    @PostMapping("/subscribe")
    public ResponseEntity<Void> subscribe(@RequestBody SubscribeRequest request) {
        pushService.subscribe(request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/unsubscribe")
    public ResponseEntity<Void> unsubscribe(@RequestBody UnsubscribeRequest request) {
        pushService.unsubscribe(request.endpoint());
        return ResponseEntity.noContent().build();
    }

    /** Probe-Benachrichtigung an alle eigenen Geraete */
    @PostMapping("/test")
    public ResponseEntity<Void> test() {
        pushService.sendToUsers(List.of(currentUserService.getCurrentUser().getId()),
                new PushService.Message("Motograph", "Benachrichtigungen funktionieren 🏍", "/app/rides.html", "test"));
        return ResponseEntity.noContent().build();
    }
}
