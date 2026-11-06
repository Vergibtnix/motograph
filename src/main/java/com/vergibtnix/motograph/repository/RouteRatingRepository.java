package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.RouteRating;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface RouteRatingRepository extends JpaRepository<RouteRating, Long> {

    Optional<RouteRating> findByRouteIdAndUserId(Long routeId, Long userId);

    long countByRouteId(Long routeId);

    @Query("select avg(r.stars) from RouteRating r where r.route.id = :routeId")
    Double averageFor(@Param("routeId") Long routeId);

    /** [routeId, Durchschnitt, Anzahl] fuer alle bewerteten Routen in einer Abfrage (Galerie) */
    @Query("select r.route.id, avg(r.stars), count(r) from RouteRating r group by r.route.id")
    java.util.List<Object[]> summaries();

    void deleteByRouteId(Long routeId);

    void deleteByUserId(Long userId);
}