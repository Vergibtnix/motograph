package com.vergibtnix.motograph.util;

import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
public class GpxParser {

    public String extractRawContent(MultipartFile file) {
        try {
            return new String(file.getBytes());
        } catch (Exception e) {
            throw new RuntimeException("Failed to read GPX file: " + e.getMessage());
        }
    }

    public double calculateDistance(String gpxContent) {
        // TODO: später mit JPX implementieren
        return 0.0;
    }

    public double calculateElevationGain(String gpxContent) {
        // TODO: später mit JPX implementieren
        return 0.0;
    }

    public double calculateDuration(String gpxContent) {
        // TODO: später mit JPX implementieren
        return 0.0;
    }
}
