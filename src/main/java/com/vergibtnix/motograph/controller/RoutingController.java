package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.service.PoiService;
import com.vergibtnix.motograph.service.RoutingService;
import com.vergibtnix.motograph.service.RoutingService.GeoPoint;
import com.vergibtnix.motograph.service.RoutingService.RoutingOptions;
import com.vergibtnix.motograph.service.RoutingService.RoutingResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/routing")
public class RoutingController {

    /** avoid* und curvy sind optional (fehlen = aus) */
    public record CalculateRequest(List<GeoPoint> points, Boolean avoidMotorways, Boolean avoidTolls, Boolean curvy) {}

    /** geometry = GeoJSON-Koordinaten [lng, lat] einer berechneten Route */
    public record PoiRequest(List<List<Double>> geometry) {}

    /** Sichtbarer Kartenausschnitt */
    public record AreaRequest(double south, double west, double north, double east) {}

    private final RoutingService routingService;
    private final PoiService poiService;

    public RoutingController(RoutingService routingService, PoiService poiService) {
        this.routingService = routingService;
        this.poiService = poiService;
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
            RoutingResult result = routingService.calculate(request.points(),
                    new RoutingOptions(Boolean.TRUE.equals(request.avoidMotorways()), Boolean.TRUE.equals(request.avoidTolls()),
                            Boolean.TRUE.equals(request.curvy())));
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("Routing fehlgeschlagen: " + e.getMessage());
        }
    }
}