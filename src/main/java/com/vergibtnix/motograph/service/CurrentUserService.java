package com.vergibtnix.motograph.service;

import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.UserRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

@Service
public class CurrentUserService {

    private final UserRepository userRepository;

    public CurrentUserService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    // Keycloak ist die Quelle fuer Konten; lokal wird beim ersten Zugriff ein passender User angelegt
    @Transactional
    public User getCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof OidcUser oidc)) {
            throw new IllegalStateException("Kein angemeldeter Benutzer");
        }

        String username = oidc.getPreferredUsername();
        User user = userRepository.findByKeycloakId(oidc.getSubject())
                // bestehende lokale Benutzer mit gleichem Namen uebernehmen
                .or(() -> userRepository.findByUsername(username).filter(u -> u.getKeycloakId() == null))
                .orElseGet(User::new);

        boolean changed = user.getId() == null
                || !Objects.equals(user.getKeycloakId(), oidc.getSubject())
                || !Objects.equals(user.getUsername(), username)
                || !Objects.equals(user.getEmail(), oidc.getEmail());
        if (!changed) {
            return user;
        }

        user.setKeycloakId(oidc.getSubject());
        user.setUsername(username);
        user.setEmail(oidc.getEmail());
        return userRepository.save(user);
    }
}
