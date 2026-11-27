package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.service.PoiService;
import com.vergibtnix.motograph.service.RoutingService.GeoPoint;
import com.vergibtnix.motograph.service.RoutingService.RoutingOptions;
import com.vergibtnix.motograph.service.RoutingService.RoutingResult;
import com.vergibtnix.motograph.service.SeasonalClosureService;
import com.vergibtnix.motograph.service.TourRoutingService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@RestController
@RequestMapping("/api/routing")
public class RoutingController {

    /**
     * avoid* und curvy sind optional (fehlen = aus).
     * departAt = geplante Abfahrt (Unix-ms, fehlt = jetzt), noiseDb = Standgeraeusch des Motorrads,
     * seasonal = saisonale Sperren beachten (fehlt = ja).
     */
    public record CalculateRequest(List<GeoPoint> points, Boolean avoidMotorways, Boolean avoidTolls, Boolean curvy,
                                   Long departAt, Integer noiseDb, Boolean seasonal) {}

    /** geometry = GeoJSON-Koordinaten [lng, lat] einer berechneten Route */
    public record PoiRequest(List<List<Double>> geometry) {}

    /** Sichtbarer Kartenausschnitt */
    public record AreaRequest(double south, double west, double north, double east) {}

    public record ClosureView(String id, String name, String country, String kind, double lat, double lng,
                              String season, Integer minNoiseDb, String note, boolean closedNow) {}

    private final TourRoutingService tourRoutingService;
    private final SeasonalClosureService closureService;
    private final PoiService poiService;
    private final ZoneId zone;

    public RoutingController(TourRoutingService tourRoutingService, SeasonalClosureService closureService,
                             PoiService poiService, @Value("${motograph.timezone:Europe/Berlin}") String zone) {
        this.tourRoutingService = tourRoutingService;
        this.closureService = closureService;
        this.poiService = poiService;
        this.zone = ZoneId.of(zone);
    }

    @PostMapping("/pois")
    public ResponseEntity<?> pois(@RequestBody PoiRequest request) {
        try {
            return ResponseEntity.ok(poiService.alongRoute(request.geometry()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    @PostMapping("/pois/area")
    public ResponseEntity<?> poisInArea(@RequestBody AreaRequest request) {
        try {
            return ResponseEntity.ok(poiService.inArea(request.south(), request.west(), request.north(), request.east()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    @PostMapping("/calculate")
    public ResponseEntity<?> calculate(@RequestBody CalculateRequest request) {
        try {
            RoutingOptions options = new RoutingOptions(Boolean.TRUE.equals(request.avoidMotorways()),
                    Boolean.TRUE.equals(request.avoidTolls()), Boolean.TRUE.equals(request.curvy()));
            Instant depart = request.departAt() != null ? Instant.ofEpochMilli(request.departAt()) : Instant.now();
            RoutingResult result = tourRoutingService.calculate(request.points(), options,
                    LocalDate.ofInstant(depart, zone), request.noiseDb(), !Boolean.FALSE.equals(request.seasonal()));
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("Routing fehlgeschlagen: " + e.getMessage());
        }
    }

    /** Katalog der saisonalen Sperren, closedNow bezogen auf das Datum (Standard: heute) */
    @GetMapping("/closures")
    public List<ClosureView> closures(@RequestParam(required = false) String date) {
        LocalDate day = date == null || date.isBlank() ? LocalDate.now(zone) : LocalDate.parse(date);
        return closureService.all().stream().map(c -> new ClosureView(c.id(), c.name(), c.country(), c.kind().name(),
                c.lat(), c.lng(), c.season(), c.minNoiseDb(), c.note(), c.closedOn(day))).toList();
    }
}
