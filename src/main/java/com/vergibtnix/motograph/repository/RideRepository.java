package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.Ride;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface RideRepository extends JpaRepository<Ride, Long> {

    List<Ride> findByStartsAtGreaterThanEqualOrderByStartsAtAsc(Instant from);

    List<Ride> findByStartsAtBeforeOrderByStartsAtDesc(Instant before);

    List<Ride> findByOrganizerId(Long organizerId);

    List<Ride> findByStartsAtBetween(Instant from, Instant to);

    @Modifying
    @Query("update Ride r set r.route = null where r.route.id = :routeId")
    void detachRoute(@Param("routeId") Long routeId);
}
