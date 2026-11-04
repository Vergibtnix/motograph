package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.repository.FavoriteRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import com.vergibtnix.motograph.repository.RouteRatingRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class RouteService {

    private final RouteRepository routeRepository;
    private final RouteRatingRepository ratingRepository;
    private final FavoriteRepository favoriteRepository;
    private final RideRepository rideRepository;
    private final CurrentUserService currentUserService;

    public RouteService(RouteRepository routeRepository,
                        RouteRatingRepository ratingRepository,
                        FavoriteRepository favoriteRepository,
                        RideRepository rideRepository,
                        CurrentUserService currentUserService) {
        this.routeRepository = routeRepository;
        this.ratingRepository = ratingRepository;
        this.favoriteRepository = favoriteRepository;
        this.rideRepository = rideRepository;
        this.currentUserService = currentUserService;
    }

    public List<Route> getAllRoutes() {
        return routeRepository.findAll();
    }

    public Route getRouteById(Long id) {
        return routeRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Route not found: " + id));
    }

    public Route createRoute(Route route) {
        if (route.getUser() == null) {
            route.setUser(currentUserService.getCurrentUser());
        }
        return routeRepository.save(route);
    }

    @Transactional
    public void deleteRoute(Long id) {
        ratingRepository.deleteByRouteId(id);
        favoriteRepository.deleteByRouteId(id);
        // Ausfahrten bleiben bestehen, nur ohne Route
        rideRepository.detachRoute(id);
        routeRepository.deleteById(id);
    }
}