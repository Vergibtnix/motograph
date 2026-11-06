package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

import java.time.Instant;

/** Kommentar bzw. Chatnachricht zu einer Ausfahrt. */
@Entity
@Table(name = "ride_comments", indexes = @Index(columnList = "ride_id, createdAt"))
public class RideComment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    private Ride ride;

    @ManyToOne(optional = false)
    private User user;

    @Column(nullable = false, length = 1000)
    private String text;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public RideComment() {}

    public RideComment(Ride ride, User user, String text) {
        this.ride = ride;
        this.user = user;
        this.text = text;
    }

    public Long getId() { return id; }
    public Ride getRide() { return ride; }
    public User getUser() { return user; }
    public String getText() { return text; }
    public Instant getCreatedAt() { return createdAt; }
}
