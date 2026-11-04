package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.model.RideParticipant.Status;
import com.vergibtnix.motograph.service.RideService;
import com.vergibtnix.motograph.service.RideService.RideRequest;
import com.vergibtnix.motograph.service.RideService.RideView;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/rides")
public class RideController {

    public record RsvpRequest(Status status) {}

    private final RideService rideService;

    public RideController(RideService rideService) {
        this.rideService = rideService;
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
}
