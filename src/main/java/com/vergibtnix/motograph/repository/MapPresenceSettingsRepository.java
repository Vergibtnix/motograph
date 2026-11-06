package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.MapPresenceSettings;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MapPresenceSettingsRepository extends JpaRepository<MapPresenceSettings, Long> {

    /** Geloeschten Fahrer aus den Freigabelisten der anderen entfernen */
    @Modifying
    @Query(value = "delete from map_presence_allowed where allowed_user_id = :userId", nativeQuery = true)
    void removeFromAllowLists(@Param("userId") Long userId);
}
