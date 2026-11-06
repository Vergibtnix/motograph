package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

/** Einfacher Schluessel-Wert-Speicher fuer serverweite Einstellungen (z.B. VAPID-Schluessel fuer Web Push). */
@Entity
@Table(name = "app_settings")
public class AppSetting {

    @Id
    @Column(name = "setting_key", length = 64)
    private String key;

    @Column(name = "setting_value", columnDefinition = "TEXT", nullable = false)
    private String value;

    public AppSetting() {}

    public AppSetting(String key, String value) {
        this.key = key;
        this.value = value;
    }

    public String getKey() { return key; }
    public String getValue() { return value; }
}
