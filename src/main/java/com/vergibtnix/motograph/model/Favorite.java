package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

@Entity
@Table(name = "favorites",
        uniqueConstraints = @UniqueConstraint(columnNames = {"route_id", "user_id"}))
public class Favorite {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    private Route route;

    @ManyToOne(optional = false)
    private User user;

    public Favorite() {}

    public Favorite(Route route, User user) {
        this.route = route;
        this.user = user;
    }

    public Long getId() { return id; }
    public Route getRoute() { return route; }
    public User getUser() { return user; }
}