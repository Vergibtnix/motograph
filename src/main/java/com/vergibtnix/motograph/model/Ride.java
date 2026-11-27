package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

import java.time.Instant;

/** Geplante Ausfahrt: Termin, Treffpunkt, optional eine gespeicherte Route. */
@Entity
@Table(name = "rides")
public class Ride {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(nullable = false)
    private Instant startsAt;

    private String meetingPoint;
    private Double meetingLat;
    private Double meetingLng;

    @ManyToOne
    private Route route;

    @ManyToOne(optional = false)
    private User organizer;

    /** Club-Ausfahrt: nur Mitglieder sehen sie, alle werden eingeladen. null = fuer alle sichtbar */
    @ManyToOne
    private Club club;

    private Instant createdAt = Instant.now();

    /** Push-Erinnerung am Vortag bzw. eine Stunde vorher schon verschickt (null bei alten Zeilen = nein) */
    private Boolean remindedDay;
    private Boolean remindedHour;

    public Ride() {}

    public Long getId() { return id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public Instant getStartsAt() { return startsAt; }
    public void setStartsAt(Instant startsAt) { this.startsAt = startsAt; }
    public String getMeetingPoint() { return meetingPoint; }
    public void setMeetingPoint(String meetingPoint) { this.meetingPoint = meetingPoint; }
    public Double getMeetingLat() { return meetingLat; }
    public void setMeetingLat(Double meetingLat) { this.meetingLat = meetingLat; }
    public Double getMeetingLng() { return meetingLng; }
    public void setMeetingLng(Double meetingLng) { this.meetingLng = meetingLng; }
    public Route getRoute() { return route; }
    public void setRoute(Route route) { this.route = route; }
    public User getOrganizer() { return organizer; }
    public void setOrganizer(User organizer) { this.organizer = organizer; }
    public Club getClub() { return club; }
    public void setClub(Club club) { this.club = club; }
    public Instant getCreatedAt() { return createdAt; }
    public boolean isRemindedDay() { return Boolean.TRUE.equals(remindedDay); }
    public void setRemindedDay(boolean remindedDay) { this.remindedDay = remindedDay; }
    public boolean isRemindedHour() { return Boolean.TRUE.equals(remindedHour); }
    public void setRemindedHour(boolean remindedHour) { this.remindedHour = remindedHour; }
}
