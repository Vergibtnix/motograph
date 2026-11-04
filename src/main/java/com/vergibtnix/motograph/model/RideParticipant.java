package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

import java.time.Instant;

/** Zu- oder Absage eines Fahrers zu einer Ausfahrt. */
@Entity
@Table(name = "ride_participants",
        uniqueConstraints = @UniqueConstraint(columnNames = {"ride_id", "user_id"}))
public class RideParticipant {

    public enum Status { YES, MAYBE, NO }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    private Ride ride;

    @ManyToOne(optional = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private Status status;

    private Instant updatedAt = Instant.now();

    public RideParticipant() {}

    public RideParticipant(Ride ride, User user, Status status) {
        this.ride = ride;
        this.user = user;
        this.status = status;
    }

    public Long getId() { return id; }
    public Ride getRide() { return ride; }
    public User getUser() { return user; }
    public Status getStatus() { return status; }

    public void setStatus(Status status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }

    public Instant getUpdatedAt() { return updatedAt; }
}
