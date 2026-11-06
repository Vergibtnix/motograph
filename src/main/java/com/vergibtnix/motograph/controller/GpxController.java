package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.service.GpxService;
import com.vergibtnix.motograph.service.GpxService.GpxDraft;
import com.vergibtnix.motograph.service.RouteService;
import com.vergibtnix.motograph.service.RouteShareService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;

@RestController
public class GpxController {

    private static final MediaType GPX = MediaType.parseMediaType("application/gpx+xml");

    private final GpxService gpxService;
    private final RouteService routeService;
    private final RouteShareService shareService;

    public GpxController(GpxService gpxService, RouteService routeService, RouteShareService shareService) {
        this.gpxService = gpxService;
        this.routeService = routeService;
        this.shareService = shareService;
    }

    /**
     * Datei als Rohdaten im Body (kein Multipart, damit kein Upload-Limit von Tomcat greift).
     * Speichert nichts: das Ergebnis wird im Planer angezeigt und dort wie gewohnt gespeichert.
     */
    @PostMapping(value = "/api/gpx/import", consumes = MediaType.ALL_VALUE)
    public ResponseEntity<GpxDraft> importGpx(@RequestBody byte[] body,
                                              @RequestHeader(value = "X-File-Name", required = false) String fileName) {
        String name = fileName == null ? null : java.net.URLDecoder.decode(fileName, StandardCharsets.UTF_8);
        return ResponseEntity.ok(gpxService.importGpx(body, name));
    }

    /** Noch nicht gespeicherte Route aus dem Planer (gleiche Felder wie beim Speichern) */
    @PostMapping("/api/gpx/export")
    public ResponseEntity<String> exportDraft(@RequestBody Route draft) {
        return gpx(draft);
    }

    @GetMapping("/api/routes/{id}/gpx")
    public ResponseEntity<String> export(@PathVariable Long id) {
        return gpx(routeService.getRouteById(id));
    }

    /** Ohne Anmeldung (wie /api/share/{token}) */
    @GetMapping("/api/share/{token}/gpx")
    public ResponseEntity<String> exportShared(@PathVariable String token) {
        return shareService.findShared(token).map(this::gpx).orElse(ResponseEntity.notFound().build());
    }

    private ResponseEntity<String> gpx(Route route) {
        return ResponseEntity.ok()
                .contentType(new MediaType(GPX, StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(GpxService.fileName(route), StandardCharsets.UTF_8).build().toString())
                .body(gpxService.export(route));
    }
}
