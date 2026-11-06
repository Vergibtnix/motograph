package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.service.GalleryService;
import com.vergibtnix.motograph.service.GalleryService.GalleryRoute;
import com.vergibtnix.motograph.service.GalleryService.Sort;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Ohne Anmeldung erreichbar (siehe SecurityConfig) */
@RestController
public class GalleryController {

    private final GalleryService galleryService;

    public GalleryController(GalleryService galleryService) {
        this.galleryService = galleryService;
    }

    @GetMapping("/api/gallery")
    public ResponseEntity<List<GalleryRoute>> search(@RequestParam(required = false) String q,
                                                     @RequestParam(required = false) Double minKm,
                                                     @RequestParam(required = false) Double maxKm,
                                                     @RequestParam(required = false) Double minCurviness,
                                                     @RequestParam(required = false) Double lat,
                                                     @RequestParam(required = false) Double lng,
                                                     @RequestParam(required = false) Double radiusKm,
                                                     @RequestParam(required = false) String sort) {
        if (q != null && q.length() > 100) q = q.substring(0, 100);
        Sort order = null;
        if (sort != null && !sort.isBlank()) {
            try {
                order = Sort.valueOf(sort.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // unbekannt -> Standard
            }
        }
        List<GalleryRoute> routes = galleryService.search(
                new GalleryService.Query(q, minKm, maxKm, minCurviness, lat, lng, radiusKm, order));
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(30, TimeUnit.SECONDS).cachePrivate()).body(routes);
    }
}
