package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.Route;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface RouteRepository extends JpaRepository<Route, Long> {

    @Modifying
    @Query("update Route r set r.user = null where r.user.id = :userId")
    void detachUser(@Param("userId") Long userId);
}