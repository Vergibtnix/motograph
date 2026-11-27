package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.RideParticipant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RideParticipantRepository extends JpaRepository<RideParticipant, Long> {

    List<RideParticipant> findByRideIdOrderByUpdatedAtAsc(Long rideId);

    Optional<RideParticipant> findByRideIdAndUserId(Long rideId, Long userId);

    void deleteByRideId(Long rideId);

    void deleteByUserId(Long userId);

    long countByUserIdAndStatus(Long userId, com.vergibtnix.motograph.model.RideParticipant.Status status);
}
