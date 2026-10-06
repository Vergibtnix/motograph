package com.vergibtnix.motograph.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class ApiOverviewController {

    @GetMapping
    public ResponseEntity<Map<String, Object>> overview() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("name", "Motograph API");
        response.put("purpose", "Lokale Verwaltung von Motorrad-Routen, Nutzern und GPX-Dateien.");
        response.put("frontend", "/app/index.html");
        response.put("endpoints", List.of(
                "GET /api/users",
                "POST /api/users",
                "DELETE /api/users/{id}",
                "GET /api/routes",
                "POST /api/routes",
                "DELETE /api/routes/{id}",
                "POST /api/gpx/upload",
                "GET /api/gpx/track/{id}"
        ));
        return ResponseEntity.ok(response);
    }
}

