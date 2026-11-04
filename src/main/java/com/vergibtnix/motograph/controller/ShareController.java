package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.service.RouteShareService;
import com.vergibtnix.motograph.util.QrCode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@RestController
public class ShareController {

    /** qrSvg = QR-Code des Links als SVG-Markup */
    public record ShareLink(String token, String url, String qrSvg) {}

    /** Oeffentliche Sicht auf eine geteilte Route (ohne E-Mail o.ae. des Erstellers) */
    public record SharedRoute(String name, double distanceKm, Double durationMin, double elevationGain, Double curviness,
                              String waypointsJson, String geometryJson, String elevationProfileJson, String sharedBy) {}

    private final RouteShareService shareService;

    public ShareController(RouteShareService shareService) {
        this.shareService = shareService;
    }

    @PostMapping("/api/routes/{id}/share")
    public ResponseEntity<ShareLink> share(@PathVariable Long id, HttpServletRequest request) {
        String token = shareService.share(id);
        // Host aus der Anfrage, damit der Link auch ueber die PC-IP vom Handy aus passt
        String url = ServletUriComponentsBuilder.fromContextPath(request)
                .path("/app/share.html").queryParam("t", token).build().toUriString();
        return ResponseEntity.ok(new ShareLink(token, url, QrCode.svg(url)));
    }

    @DeleteMapping("/api/routes/{id}/share")
    public ResponseEntity<Void> unshare(@PathVariable Long id) {
        shareService.unshare(id);
        return ResponseEntity.noContent().build();
    }

    /** Ohne Anmeldung erreichbar (siehe SecurityConfig) */
    @GetMapping("/api/share/{token}")
    public ResponseEntity<SharedRoute> shared(@PathVariable String token) {
        return shareService.findShared(token)
                .map(ShareController::toShared)
                .map(body -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body))
                .orElse(ResponseEntity.notFound().build());
    }

    private static SharedRoute toShared(Route r) {
        return new SharedRoute(r.getName(), r.getDistanceKm(), r.getDurationMin(), r.getElevationGain(), r.getCurviness(),
                r.getWaypointsJson(), r.getGeometryJson(), r.getElevationProfileJson(),
                r.getUser() != null ? r.getUser().getUsername() : null);
    }
}
