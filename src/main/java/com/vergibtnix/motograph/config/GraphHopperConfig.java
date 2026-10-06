package com.vergibtnix.motograph.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GraphHopperConfig {

    @Bean
    public String graphHopperInstance() {
        // Hier später: GraphHopper initialisieren
        // z.B. Pfad zu OSM‑Daten, Routing‑Profile, Cache usw.
        return "GraphHopper initialized (placeholder)";
    }
}
