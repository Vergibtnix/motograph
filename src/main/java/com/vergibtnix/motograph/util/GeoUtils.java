package com.vergibtnix.motograph.util;

import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class GeoUtils {

    private static final double EARTH_RADIUS_KM = 6371.0;

    /** Abstand, in dem die Strecke fuer die Kurvigkeit neu abgetastet wird (gleichmaessig, unabhaengig von der Punktdichte). */
    private static final double CURVINESS_STEP_KM = 0.04;

    public double haversine(double lat1, double lon1, double lat2, double lon2) {
        return distanceKm(lat1, lon1, lat2, lon2);
    }

    public static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);

        double a =
                Math.sin(dLat / 2) * Math.sin(dLat / 2) +
                        Math.cos(Math.toRadians(lat1)) *
                                Math.cos(Math.toRadians(lat2)) *
                                Math.sin(dLon / 2) * Math.sin(dLon / 2);

        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));

        return EARTH_RADIUS_KM * c;
    }

    /** Fahrtrichtung in Grad (0 = Norden, 90 = Osten) */
    public static double bearingDeg(double lat1, double lon1, double lat2, double lon2) {
        double phi1 = Math.toRadians(lat1);
        double phi2 = Math.toRadians(lat2);
        double dLon = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dLon) * Math.cos(phi2);
        double x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLon);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    /** line = GeoJSON-Koordinaten [lng, lat] -> Streckenkilometer je Punkt */
    public static double[] cumulativeKm(List<List<Double>> line) {
        double[] km = new double[line.size()];
        for (int i = 1; i < line.size(); i++) {
            List<Double> a = line.get(i - 1);
            List<Double> b = line.get(i);
            km[i] = km[i - 1] + distanceKm(a.get(1), a.get(0), b.get(1), b.get(0));
        }
        return km;
    }

    /**
     * Kurvigkeit einer Strecke in Grad Richtungsaenderung pro Kilometer.
     * Die Linie wird alle 40 m neu abgetastet, damit dicht gezeichnete Geraden nicht als kurvig zaehlen
     * und grob gezeichnete Kurven nicht untergehen.
     * Gemessen an echten Valhalla-Routen: Muenchen-Salzburg ueber die Autobahn ~26,
     * Garmisch-Innsbruck ueber Land ~135-150, Timmelsjoch ~370.
     *
     * @param line GeoJSON-Koordinaten [lng, lat]
     * @return 0, wenn die Strecke kuerzer als 1 km ist
     */
    public static double curviness(List<List<Double>> line) {
        if (line == null || line.size() < 3) return 0;

        double[] km = cumulativeKm(line);
        double total = km[km.length - 1];
        if (total < 1) return 0;

        double turned = 0;
        Double previousBearing = null;
        double[] last = pointAt(line, km, 0);
        int segment = 0;
        for (double at = CURVINESS_STEP_KM; at <= total; at += CURVINESS_STEP_KM) {
            while (segment < km.length - 2 && km[segment + 1] < at) segment++;
            double[] next = interpolate(line, km, segment, at);
            double bearing = bearingDeg(last[0], last[1], next[0], next[1]);
            if (previousBearing != null) {
                double delta = Math.abs(bearing - previousBearing) % 360;
                turned += delta > 180 ? 360 - delta : delta;
            }
            previousBearing = bearing;
            last = next;
        }
        return turned / total;
    }

    /** [lat, lng] bei Streckenkilometer at */
    private static double[] pointAt(List<List<Double>> line, double[] km, double at) {
        int segment = 0;
        while (segment < km.length - 2 && km[segment + 1] < at) segment++;
        return interpolate(line, km, segment, at);
    }

    private static double[] interpolate(List<List<Double>> line, double[] km, int segment, double at) {
        List<Double> a = line.get(segment);
        List<Double> b = line.get(segment + 1);
        double length = km[segment + 1] - km[segment];
        double t = length <= 0 ? 0 : Math.max(0, Math.min(1, (at - km[segment]) / length));
        return new double[]{a.get(1) + (b.get(1) - a.get(1)) * t, a.get(0) + (b.get(0) - a.get(0)) * t};
    }
}
