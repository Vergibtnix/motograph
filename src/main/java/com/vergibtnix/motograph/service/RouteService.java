package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.repository.ClubRouteRepository;
import com.vergibtnix.motograph.repository.FavoriteRepository;
import com.vergibtnix.motograph.repository.RideRepository;
import com.vergibtnix.motograph.repository.RouteRatingRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import com.vergibtnix.motograph.repository.TripRepository;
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
    private final TripRepository tripRepository;
    private final ClubRouteRepository clubRouteRepository;

    public RouteService(RouteRepository routeRepository,
                        RouteRatingRepository ratingRepository,
                        FavoriteRepository favoriteRepository,
                        RideRepository rideRepository,
                        CurrentUserService currentUserService,
                        TripRepository tripRepository,
                        ClubRouteRepository clubRouteRepository) {
        this.routeRepository = routeRepository;
        this.ratingRepository = ratingRepository;
        this.favoriteRepository = favoriteRepository;
        this.rideRepository = rideRepository;
        this.currentUserService = currentUserService;
        this.tripRepository = tripRepository;
        this.clubRouteRepository = clubRouteRepository;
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
        // Ausfahrten und aufgezeichnete Fahrten bleiben bestehen, nur ohne Route
        rideRepository.detachRoute(id);
        tripRepository.detachRoute(id);
        tripRepository.detachSharedRoute(id);
        clubRouteRepository.deleteByRouteId(id);
        routeRepository.deleteById(id);
    }
}
