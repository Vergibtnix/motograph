package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.Favorite;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface FavoriteRepository extends JpaRepository<Favorite, Long> {

    Optional<Favorite> findByRouteIdAndUserId(Long routeId, Long userId);

    boolean existsByRouteIdAndUserId(Long routeId, Long userId);

    List<Favorite> findByUserId(Long userId);

    void deleteByRouteIdAndUserId(Long routeId, Long userId);

    void deleteByRouteId(Long routeId);

    void deleteByUserId(Long userId);
}