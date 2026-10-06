package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.service.GpxService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/gpx")
public class GpxController {

    private final GpxService gpxService;

    public GpxController(GpxService gpxService) {
        this.gpxService = gpxService;
    }

    @PostMapping("/upload")
    public ResponseEntity<String> uploadGpx(@RequestParam("file") MultipartFile file) {
        String result = gpxService.processGpxFile(file);
        return ResponseEntity.ok(result);
    }

    @GetMapping("/track/{id}")
    public ResponseEntity<Object> getTrack(@PathVariable Long id) {
        return ResponseEntity.ok(gpxService.getTrack(id));
    }
}
