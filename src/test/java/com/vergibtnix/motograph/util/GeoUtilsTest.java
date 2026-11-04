package com.vergibtnix.motograph.util;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GeoUtilsTest {

    /** Gerade nach Osten, dicht und ungleichmaessig gezeichnet */
    @Test
    void straightLineIsNotCurvy() {
        List<List<Double>> line = new ArrayList<>();
        for (double lng = 11.0; lng <= 11.2; lng += 0.0003 + (lng * 1000 % 3) * 0.0001) {
            line.add(List.of(lng, 47.5));
        }
        assertThat(GeoUtils.curviness(line)).isLessThan(5);
    }

    /** Schlangenlinie mit engen Kurven (Passstrasse) */
    @Test
    void serpentineIsVeryCurvy() {
        List<List<Double>> line = new ArrayList<>();
        for (int i = 0; i <= 2000; i++) {
            double t = i / 2000.0;
            // ~10 km nach Norden, dabei 40 Schwuenge von +-150 m
            line.add(List.of(11.0 + 0.002 * Math.sin(t * 40 * 2 * Math.PI), 47.0 + 0.09 * t));
        }
        assertThat(GeoUtils.curviness(line)).isGreaterThan(150);
    }

    @Test
    void gentleCurvesScoreBetweenStraightAndSerpentine() {
        List<List<Double>> line = new ArrayList<>();
        for (int i = 0; i <= 2000; i++) {
            double t = i / 2000.0;
            line.add(List.of(11.0 + 0.004 * Math.sin(t * 6 * 2 * Math.PI), 47.0 + 0.18 * t));
        }
        assertThat(GeoUtils.curviness(line)).isBetween(10.0, 80.0);
    }

    @Test
    void shortOrEmptyLinesScoreZero() {
        assertThat(GeoUtils.curviness(null)).isZero();
        assertThat(GeoUtils.curviness(List.of(List.of(11.0, 47.0), List.of(11.001, 47.0)))).isZero();
    }

    @Test
    void bearingPointsTheRightWay() {
        assertThat(GeoUtils.bearingDeg(47, 11, 48, 11)).isCloseTo(0, org.assertj.core.data.Offset.offset(0.5));
        assertThat(GeoUtils.bearingDeg(47, 11, 47, 12)).isCloseTo(90, org.assertj.core.data.Offset.offset(0.5));
    }

    @Test
    void qrCodeIsSvg() {
        String svg = QrCode.svg("http://localhost:8083/app/share.html?t=abc");
        assertThat(svg).startsWith("<svg").contains("<path").endsWith("</svg>");
    }
}
