package com.vergibtnix.motograph.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "routes")
public class Route {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;
    private double distanceKm;
    private double elevationGain;

    private Double durationMin;

    /** JSON: [{"label":"Wien","lat":48.2,"lng":16.3}, ...] (Start, Zwischenstopps, Ziel) */
    @Column(columnDefinition = "TEXT")
    private String waypointsJson;

    /** JSON: [[lng,lat],[lng,lat], ...] (berechnete Strecke, GeoJSON-Reihenfolge) */
    @Column(columnDefinition = "TEXT")
    private String geometryJson;

    /** JSON: [[km, hoehe], ...] (Hoehenprofil entlang der Strecke) */
    @Column(columnDefinition = "TEXT")
    private String elevationProfileJson;

    /** Grad Richtungsaenderung pro km (siehe GeoUtils.curviness), null bei alten/manuellen Routen */
    private Double curviness;

    /** Geheimer Teil des oeffentlichen Links (/app/share.html?t=...), null = nicht geteilt */
    @JsonIgnore
    @Column(unique = true, length = 32)
    private String shareToken;

    /** In der oeffentlichen Galerie gelistet (nur zusammen mit shareToken); null bei alten Routen = nein */
    @JsonIgnore
    private Boolean published;

    private Instant createdAt = Instant.now();

    @ManyToOne
    private User user;

    public Route() {}

    public Route(String name, double distanceKm, double elevationGain, User user) {
        this.name = name;
        this.distanceKm = distanceKm;
        this.elevationGain = elevationGain;
        this.user = user;
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public double getDistanceKm() { return distanceKm; }
    public void setDistanceKm(double distanceKm) { this.distanceKm = distanceKm; }
    public double getElevationGain() { return elevationGain; }
    public void setElevationGain(double elevationGain) { this.elevationGain = elevationGain; }
    public Double getDurationMin() { return durationMin; }
    public void setDurationMin(Double durationMin) { this.durationMin = durationMin; }
    public String getWaypointsJson() { return waypointsJson; }
    public void setWaypointsJson(String waypointsJson) { this.waypointsJson = waypointsJson; }
    public String getGeometryJson() { return geometryJson; }
    public void setGeometryJson(String geometryJson) { this.geometryJson = geometryJson; }
    public String getElevationProfileJson() { return elevationProfileJson; }
    public void setElevationProfileJson(String elevationProfileJson) { this.elevationProfileJson = elevationProfileJson; }
    public Double getCurviness() { return curviness; }
    public void setCurviness(Double curviness) { this.curviness = curviness; }
    public String getShareToken() { return shareToken; }
    public void setShareToken(String shareToken) { this.shareToken = shareToken; }
    public boolean isPublished() { return Boolean.TRUE.equals(published) && shareToken != null; }
    public void setPublished(boolean published) { this.published = published; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }
}