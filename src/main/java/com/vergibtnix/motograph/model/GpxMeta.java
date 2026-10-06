package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

@Entity
@Table(name = "gpx_meta")
public class GpxMeta {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private double distanceKm;
    private double elevationGain;
    private double durationMinutes;

    @OneToOne
    private Track track;

    public GpxMeta() {}

    public GpxMeta(double distanceKm, double elevationGain, double durationMinutes, Track track) {
        this.distanceKm = distanceKm;
        this.elevationGain = elevationGain;
        this.durationMinutes = durationMinutes;
        this.track = track;
    }

    public Long getId() {
        return id;
    }

    public double getDistanceKm() {
        return distanceKm;
    }

    public void setDistanceKm(double distanceKm) {
        this.distanceKm = distanceKm;
    }

    public double getElevationGain() {
        return elevationGain;
    }

    public void setElevationGain(double elevationGain) {
        this.elevationGain = elevationGain;
    }

    public double getDurationMinutes() {
        return durationMinutes;
    }

    public void setDurationMinutes(double durationMinutes) {
        this.durationMinutes = durationMinutes;
    }

    public Track getTrack() {
        return track;
    }

    public void setTrack(Track track) {
        this.track = track;
    }
}
