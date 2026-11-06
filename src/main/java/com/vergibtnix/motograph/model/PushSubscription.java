package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

import java.time.Instant;

/** Web-Push-Abo eines Browsers (ein Fahrer kann mehrere Geraete haben). */
@Entity
@Table(name = "push_subscriptions")
public class PushSubscription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    private User user;

    /** URL des Push-Dienstes (FCM, Mozilla, Apple, Microsoft), eindeutig pro Browser */
    @Column(nullable = false, unique = true, length = 1024)
    private String endpoint;

    /** Oeffentlicher Schluessel des Browsers (Base64url, 65 Bytes unkomprimiert) */
    @Column(nullable = false, length = 128)
    private String p256dh;

    /** Auth-Secret des Browsers (Base64url, 16 Bytes) */
    @Column(nullable = false, length = 64)
    private String auth;

    private Instant createdAt = Instant.now();

    public PushSubscription() {}

    public PushSubscription(User user, String endpoint, String p256dh, String auth) {
        this.user = user;
        this.endpoint = endpoint;
        this.p256dh = p256dh;
        this.auth = auth;
    }

    public Long getId() { return id; }
    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }
    public String getEndpoint() { return endpoint; }
    public String getP256dh() { return p256dh; }
    public void setP256dh(String p256dh) { this.p256dh = p256dh; }
    public String getAuth() { return auth; }
    public void setAuth(String auth) { this.auth = auth; }
    public Instant getCreatedAt() { return createdAt; }
}
