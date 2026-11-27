package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.Route;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface RouteRepository extends JpaRepository<Route, Long> {

    Optional<Route> findByShareToken(String shareToken);

    /** Galerie: veroeffentlicht und (noch) geteilt */
    List<Route> findByPublishedTrueAndShareTokenIsNotNull();

    List<Route> findByUserIdOrderByCreatedAtDesc(Long userId);

    long countByUserId(Long userId);

    @Modifying
    @Query("update Route r set r.user = null where r.user.id = :userId")
    void detachUser(@Param("userId") Long userId);
}