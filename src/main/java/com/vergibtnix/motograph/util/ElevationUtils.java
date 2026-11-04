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

    /**
     * Wie {@link #calculateElevationGain}, zaehlt aber erst Aenderungen ab {@code threshold} Metern.
     * Filtert das Rauschen des Hoehenmodells, das sonst bei flachen Strecken Hoehenmeter "erfindet".
     * Liefert [anstieg, abstieg].
     */
    public double[] calculateGainAndLoss(double[] elevationPoints, double threshold) {
        if (elevationPoints.length < 2) {
            return new double[]{0, 0};
        }

        double gain = 0.0;
        double loss = 0.0;
        double reference = elevationPoints[0];

        for (int i = 1; i < elevationPoints.length; i++) {
            double diff = elevationPoints[i] - reference;
            if (diff >= threshold) {
                gain += diff;
                reference = elevationPoints[i];
            } else if (diff <= -threshold) {
                loss -= diff;
                reference = elevationPoints[i];
            }
        }

        return new double[]{gain, loss};
    }
}
