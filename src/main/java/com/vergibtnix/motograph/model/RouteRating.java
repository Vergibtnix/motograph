package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

@Entity
@Table(name = "route_ratings",
        uniqueConstraints = @UniqueConstraint(columnNames = {"route_id", "user_id"}))
public class RouteRating {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    private Route route;

    @ManyToOne(optional = false)
    private User user;

    private int stars;

    public RouteRating() {}

    public RouteRating(Route route, User user, int stars) {
        this.route = route;
        this.user = user;
        this.stars = stars;
    }

    public Long getId() { return id; }
    public Route getRoute() { return route; }
    public User getUser() { return user; }
    public int getStars() { return stars; }
    public void setStars(int stars) { this.stars = stars; }
}