package com.vergibtnix.motograph.repository;

import com.vergibtnix.motograph.model.AppSetting;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppSettingRepository extends JpaRepository<AppSetting, String> {
}
