package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.service.RouteFeedbackService;
import com.vergibtnix.motograph.service.RouteService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/routes")
public class RouteController {

    public record RatingRequest(@Min(1) @Max(5) int stars) {}

    private final RouteService routeService;
    private final RouteFeedbackService feedbackService;

    public RouteController(RouteService routeService, RouteFeedbackService feedbackService) {
        this.routeService = routeService;
        this.feedbackService = feedbackService;
    }

    @GetMapping
    public ResponseEntity<List<Route>> getAllRoutes() {
        return ResponseEntity.ok(routeService.getAllRoutes());
    }

    @GetMapping("/overview")
    public ResponseEntity<List<RouteFeedbackService.RouteOverview>> overview() {
        return ResponseEntity.ok(feedbackService.overview());
    }

    @GetMapping("/favorites")
    public ResponseEntity<List<RouteFeedbackService.RouteOverview>> favorites() {
        return ResponseEntity.ok(feedbackService.favorites());
    }

    @GetMapping("/{id}")
    public ResponseEntity<Route> getRouteById(@PathVariable Long id) {
        return ResponseEntity.ok(routeService.getRouteById(id));
    }

    @PostMapping
    public ResponseEntity<Route> createRoute(@RequestBody Route route) {
        return ResponseEntity.ok(routeService.createRoute(route));
    }

    @PostMapping("/{id}/rating")
    public ResponseEntity<RouteFeedbackService.RouteOverview> rate(@PathVariable Long id,
                                                                   @Valid @RequestBody RatingRequest request) {
        return ResponseEntity.ok(feedbackService.rate(id, request.stars()));
    }

    @PostMapping("/{id}/favorite")
    public ResponseEntity<RouteFeedbackService.RouteOverview> addFavorite(@PathVariable Long id) {
        return ResponseEntity.ok(feedbackService.addFavorite(id));
    }

    @DeleteMapping("/{id}/favorite")
    public ResponseEntity<RouteFeedbackService.RouteOverview> removeFavorite(@PathVariable Long id) {
        return ResponseEntity.ok(feedbackService.removeFavorite(id));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteRoute(@PathVariable Long id) {
        routeService.deleteRoute(id);
        return ResponseEntity.noContent().build();
    }
}