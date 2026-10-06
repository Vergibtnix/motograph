package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

@Entity
@Table(name = "tracks")
public class Track {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String gpxFileName;

    @Lob
    private String gpxContent;

    @OneToOne
    private Route route;

    public Track() {}

    public Track(String gpxFileName, String gpxContent, Route route) {
        this.gpxFileName = gpxFileName;
        this.gpxContent = gpxContent;
        this.route = route;
    }

    public Long getId() {
        return id;
    }

    public String getGpxFileName() {
        return gpxFileName;
    }

    public void setGpxFileName(String gpxFileName) {
        this.gpxFileName = gpxFileName;
    }

    public String getGpxContent() {
        return gpxContent;
    }

    public void setGpxContent(String gpxContent) {
        this.gpxContent = gpxContent;
    }

    public Route getRoute() {
        return route;
    }

    public void setRoute(Route route) {
        this.route = route;
    }
}
