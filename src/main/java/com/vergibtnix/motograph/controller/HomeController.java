package com.vergibtnix.motograph.controller;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class HomeController {

    /** Angemeldet: direkt ins Dashboard, sonst die oeffentliche Willkommensseite mit Anmelden/Registrieren */
    @GetMapping("/")
    public String home(Authentication authentication) {
        boolean loggedIn = authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
        return loggedIn ? "redirect:/app/index.html" : "redirect:/app/welcome.html";
    }
}
