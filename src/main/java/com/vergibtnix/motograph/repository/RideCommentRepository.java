package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.RideComment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface RideCommentRepository extends JpaRepository<RideComment, Long> {

    List<RideComment> findByRideIdOrderByCreatedAtAsc(Long rideId);

    long countByRideId(Long rideId);

    void deleteByRideId(Long rideId);

    @Modifying
    @Query("delete from RideComment c where c.user.id = :userId")
    void deleteByUserId(@Param("userId") Long userId);
}
