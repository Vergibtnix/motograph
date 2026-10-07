package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.service.RoutingService;
import com.vergibtnix.motograph.service.RoutingService.GeoPoint;
import com.vergibtnix.motograph.service.RoutingService.RoutingResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/routing")
public class RoutingController {

    public record CalculateRequest(List<GeoPoint> points) {}

    private final RoutingService routingService;

    public RoutingController(RoutingService routingService) {
        this.routingService = routingService;
    }

    @PostMapping("/calculate")
    public ResponseEntity<?> calculate(@RequestBody CalculateRequest request) {
        try {
            RoutingResult result = routingService.calculate(request.points());
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("Routing fehlgeschlagen: " + e.getMessage());
        }
    }
}