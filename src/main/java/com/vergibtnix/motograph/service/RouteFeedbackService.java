package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Favorite;
import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.model.RouteRating;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.FavoriteRepository;
import com.vergibtnix.motograph.repository.RouteRatingRepository;
import com.vergibtnix.motograph.repository.RouteRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class RouteFeedbackService {

    public record RouteOverview(Long id, String name, double distanceKm, Double durationMin,
                                String waypointsJson, String geometryJson,
                                Double averageRating, long ratingCount,
                                Integer myRating, boolean favorite,
                                Double curviness, boolean mine, boolean shared, boolean published) {}

    private final RouteRepository routeRepository;
    private final RouteRatingRepository ratingRepository;
    private final FavoriteRepository favoriteRepository;
    private final CurrentUserService currentUserService;

    public RouteFeedbackService(RouteRepository routeRepository,
                                RouteRatingRepository ratingRepository,
                                FavoriteRepository favoriteRepository,
                                CurrentUserService currentUserService) {
        this.routeRepository = routeRepository;
        this.ratingRepository = ratingRepository;
        this.favoriteRepository = favoriteRepository;
        this.currentUserService = currentUserService;
    }

    public List<RouteOverview> overview() {
        User user = currentUserService.getCurrentUser();
        return routeRepository.findAll().stream().map(r -> toOverview(r, user)).toList();
    }

    public List<RouteOverview> favorites() {
        User user = currentUserService.getCurrentUser();
        return favoriteRepository.findByUserId(user.getId()).stream()
                .map(f -> toOverview(f.getRoute(), user)).toList();
    }

    @Transactional
    public RouteOverview rate(Long routeId, int stars) {
        User user = currentUserService.getCurrentUser();
        Route route = findRoute(routeId);
        RouteRating rating = ratingRepository.findByRouteIdAndUserId(routeId, user.getId())
                .orElseGet(() -> new RouteRating(route, user, stars));
        rating.setStars(stars);
        ratingRepository.save(rating);
        return toOverview(route, user);
    }

    @Transactional
    public RouteOverview addFavorite(Long routeId) {
        User user = currentUserService.getCurrentUser();
        Route route = findRoute(routeId);
        if (!favoriteRepository.existsByRouteIdAndUserId(routeId, user.getId())) {
            favoriteRepository.save(new Favorite(route, user));
        }
        return toOverview(route, user);
    }

    @Transactional
    public RouteOverview removeFavorite(Long routeId) {
        User user = currentUserService.getCurrentUser();
        Route route = findRoute(routeId);
        favoriteRepository.deleteByRouteIdAndUserId(routeId, user.getId());
        return toOverview(route, user);
    }

    private Route findRoute(Long id) {
        return routeRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Route not found: " + id));
    }

    private RouteOverview toOverview(Route r, User user) {
        Integer mine = ratingRepository.findByRouteIdAndUserId(r.getId(), user.getId())
                .map(RouteRating::getStars).orElse(null);
        return new RouteOverview(
                r.getId(), r.getName(), r.getDistanceKm(), r.getDurationMin(),
                r.getWaypointsJson(), r.getGeometryJson(),
                ratingRepository.averageFor(r.getId()),
                ratingRepository.countByRouteId(r.getId()),
                mine,
                favoriteRepository.existsByRouteIdAndUserId(r.getId(), user.getId()),
                r.getCurviness(),
                RouteShareService.mayManage(r, user),
                r.getShareToken() != null,
                r.isPublished());
    }
}