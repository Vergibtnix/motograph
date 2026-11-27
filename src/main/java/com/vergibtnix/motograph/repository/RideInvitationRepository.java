package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.RideInvitation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RideInvitationRepository extends JpaRepository<RideInvitation, Long> {

    List<RideInvitation> findByRideIdOrderByCreatedAtAsc(Long rideId);

    boolean existsByRideIdAndUserId(Long rideId, Long userId);

    void deleteByRideIdAndUserId(Long rideId, Long userId);

    void deleteByRideId(Long rideId);

    void deleteByUserId(Long userId);

    /** Hat dieser Fahrer schon jemanden zu einer seiner Ausfahrten eingeladen? */
    boolean existsByRideOrganizerId(Long organizerId);
}
