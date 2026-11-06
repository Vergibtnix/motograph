package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.service.MapPresenceService;
import com.vergibtnix.motograph.service.MapPresenceService.*;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/presence")
public class MapPresenceController {

    private final MapPresenceService presenceService;

    public MapPresenceController(MapPresenceService presenceService) {
        this.presenceService = presenceService;
    }

    /** Fahrer, die ich gerade sehen darf */
    @GetMapping
    public ResponseEntity<MapView> visible() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(presenceService.visible());
    }

    @GetMapping("/settings")
    public ResponseEntity<SettingsView> settings() {
        return ResponseEntity.ok(presenceService.settings());
    }

    @PutMapping("/settings")
    public ResponseEntity<SettingsView> save(@RequestBody SettingsRequest request) {
        return ResponseEntity.ok(presenceService.save(request));
    }

    @GetMapping("/people")
    public ResponseEntity<List<Person>> people() {
        return ResponseEntity.ok(presenceService.people());
    }

    @PostMapping("/position")
    public ResponseEntity<Map<String, Boolean>> position(@RequestBody PositionRequest request) {
        return ResponseEntity.ok(Map.of("accepted", presenceService.report(request)));
    }

    @DeleteMapping("/position")
    public ResponseEntity<Void> leave() {
        presenceService.leave();
        return ResponseEntity.noContent().build();
    }
}
