package com.vergibtnix.motograph.model;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/**
 * Einwilligung eines Fahrers, auf der Karte fuer andere sichtbar zu sein, und wer ihn sehen darf.
 * Gespeichert wird nur die Entscheidung, nie der Standort (der bleibt im Speicher, siehe MapPresenceService).
 */
@Entity
@Table(name = "map_presence_settings")
public class MapPresenceSettings {

    public enum Visibility {
        /** alle angemeldeten Motograph-Fahrer */
        ALL,
        /** nur die ausgewaehlten Fahrer (allowedUserIds) */
        SELECTED
    }

    /** = User.id (ein Eintrag pro Fahrer) */
    @Id
    private Long userId;

    @Column(nullable = false)
    private boolean sharing;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Visibility visibility = Visibility.ALL;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "map_presence_allowed", joinColumns = @JoinColumn(name = "owner_id"))
    @Column(name = "allowed_user_id")
    private Set<Long> allowedUserIds = new HashSet<>();

    /** Wann zuletzt im Pop-up entschieden (auch "Nein" zaehlt, damit nicht staendig gefragt wird) */
    private Instant decidedAt;

    public MapPresenceSettings() {}

    public MapPresenceSettings(Long userId) {
        this.userId = userId;
    }

    public Long getUserId() { return userId; }
    public boolean isSharing() { return sharing; }
    public void setSharing(boolean sharing) { this.sharing = sharing; }
    public Visibility getVisibility() { return visibility; }
    public void setVisibility(Visibility visibility) { this.visibility = visibility; }
    public Set<Long> getAllowedUserIds() { return allowedUserIds; }
    public void setAllowedUserIds(Set<Long> allowedUserIds) { this.allowedUserIds = allowedUserIds; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }

    /** Darf viewerId diesen Fahrer sehen? */
    public boolean visibleTo(Long viewerId) {
        if (!sharing || viewerId == null || viewerId.equals(userId)) return false;
        return visibility == Visibility.ALL || allowedUserIds.contains(viewerId);
    }
}
