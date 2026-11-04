package com.vergibtnix.motograph.controller;

import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.service.CurrentUserService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
public class AuthController {

    public record Me(Long id, String username, String email, String csrfToken) {}

    private final CurrentUserService currentUserService;

    public AuthController(CurrentUserService currentUserService) {
        this.currentUserService = currentUserService;
    }

    @GetMapping("/register")
    public String register() {
        return "redirect:/oauth2/authorization/keycloak?register";
    }

    // csrfToken wird fuer das Logout-Formular gebraucht; der Zugriff sorgt ausserdem dafuer, dass das XSRF-TOKEN-Cookie gesetzt wird
    @GetMapping("/api/me")
    @ResponseBody
    public ResponseEntity<Me> me(CsrfToken csrfToken) {
        User user = currentUserService.getCurrentUser();
        return ResponseEntity.ok(new Me(user.getId(), user.getUsername(), user.getEmail(), csrfToken.getToken()));
    }
}
