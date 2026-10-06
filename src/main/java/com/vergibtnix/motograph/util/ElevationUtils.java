package com.vergibtnix.motograph.util;

import org.springframework.stereotype.Component;

@Component
public class ElevationUtils {

    public double calculateElevationGain(double[] elevationPoints) {
        double gain = 0.0;

        for (int i = 1; i < elevationPoints.length; i++) {
            double diff = elevationPoints[i] - elevationPoints[i - 1];
            if (diff > 0) {
                gain += diff;
            }
        }

        return gain;
    }
}
