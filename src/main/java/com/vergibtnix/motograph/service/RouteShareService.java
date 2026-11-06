package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.RouteRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;

/** Oeffentliche Links fuer Routen: wer den Link kennt, kann die Route ohne Konto ansehen. */
@Service
public class RouteShareService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final RouteRepository routeRepository;
    private final CurrentUserService currentUserService;

    public RouteShareService(RouteRepository routeRepository, CurrentUserService currentUserService) {
        this.routeRepository = routeRepository;
        this.currentUserService = currentUserService;
    }

    /** Teilen darf der Ersteller; Routen ohne Ersteller (alt/manuell) darf jeder angemeldete Fahrer teilen. */
    public static boolean mayManage(Route route, User user) {
        return route.getUser() == null || Objects.equals(route.getUser().getId(), user.getId());
    }

    /** Liefert den bestehenden Token oder legt einen neuen an. */
    @Transactional
    public String share(Long routeId) {
        Route route = manageableRoute(routeId);
        if (route.getShareToken() == null) {
            route.setShareToken(newToken());
            routeRepository.save(route);
        }
        return route.getShareToken();
    }

    /** Alter Link funktioniert danach nicht mehr, die Route verschwindet auch aus der Galerie. */
    @Transactional
    public void unshare(Long routeId) {
        Route route = manageableRoute(routeId);
        route.setShareToken(null);
        route.setPublished(false);
        routeRepository.save(route);
    }

    /** In der Galerie zeigen bzw. herausnehmen. Veroeffentlichen teilt die Route automatisch (Galerie verlinkt den Link). */
    @Transactional
    public Route setPublished(Long routeId, boolean published) {
        Route route = manageableRoute(routeId);
        if (published && route.getShareToken() == null) {
            route.setShareToken(newToken());
        }
        route.setPublished(published);
        return routeRepository.save(route);
    }

    public boolean isPublished(Long routeId) {
        return routeRepository.findById(routeId).map(Route::isPublished).orElse(false);
    }

    public Optional<Route> findShared(String token) {
        if (token == null || token.isBlank() || token.length() > 32) return Optional.empty();
        return routeRepository.findByShareToken(token);
    }

    private Route manageableRoute(Long routeId) {
        Route route = routeRepository.findById(routeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Route nicht gefunden"));
        if (!mayManage(route, currentUserService.getCurrentUser())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Nur der Ersteller kann diese Route teilen.");
        }
        return route;
    }

    // 16 Zufallsbytes = 22 Zeichen, nicht erratbar
    private static String newToken() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
