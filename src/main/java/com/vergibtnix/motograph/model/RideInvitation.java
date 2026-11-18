package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

import java.time.Instant;

/** Einladung des Organisators an einen Fahrer. Offen, solange der Fahrer noch nicht zu-/abgesagt hat. */
@Entity
@Table(name = "ride_invitations",
        uniqueConstraints = @UniqueConstraint(columnNames = {"ride_id", "user_id"}))
public class RideInvitation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    private Ride ride;

    @ManyToOne(optional = false)
    private User user;

    private Instant createdAt = Instant.now();

    public RideInvitation() {}

    public RideInvitation(Ride ride, User user) {
        this.ride = ride;
        this.user = user;
    }

    public Long getId() { return id; }
    public Ride getRide() { return ride; }
    public User getUser() { return user; }
    public Instant getCreatedAt() { return createdAt; }
}
