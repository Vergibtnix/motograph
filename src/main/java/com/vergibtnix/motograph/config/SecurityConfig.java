package com.vergibtnix.motograph.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import org.springframework.web.util.UriComponentsBuilder;

@Configuration
public class SecurityConfig {

    private static final String AUTHORIZATION_BASE_URI = "/oauth2/authorization";

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   ClientRegistrationRepository clients,
                                                   LogoutSuccessHandler keycloakLogout) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/app/styles.css", "/app/home.css", "/app/mobile.css", "/app/ui.css", "/app/assets/**",
                                "/favicon.ico", "/error", "/register").permitAll()
                        // Startseite entscheidet selbst (Willkommen oder Dashboard), Infoseiten sind oeffentlich
                        .requestMatchers("/", "/app/welcome.html", "/app/impressum.html", "/app/datenschutz.html").permitAll()
                        // Geteilte Routen: Link funktioniert auch ohne Konto (Token im Link ist das Geheimnis)
                        .requestMatchers("/app/share.html", "/app/share.js", "/app/basemap.js","/api/share/*", "/api/share/*/gpx").permitAll()
                        // Galerie: nur veroeffentlichte Routen, ebenfalls ohne Konto
                        .requestMatchers("/app/gallery.html", "/app/gallery.js", "/api/gallery").permitAll()
                        // PWA: Manifest und Icons laedt der Browser ohne Cookies, den Service Worker auch beim Update
                        // nach abgelaufener Sitzung. Alle drei enthalten nichts Vertrauliches.
                        .requestMatchers("/app/manifest.webmanifest", "/app/sw.js", "/app/icons/**").permitAll()
                        .anyRequest().authenticated())
                // Nicht angemeldete API-Aufrufe bekommen 401 statt eines Redirects auf die Login-Seite
                .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                        PathPatternRequestMatcher.withDefaults().matcher("/api/**")))
                .oauth2Login(login -> login
                        .authorizationEndpoint(a -> a.authorizationRequestResolver(registrationAwareResolver(clients))))
                .logout(logout -> logout.logoutSuccessHandler(keycloakLogout))
                // Token als Cookie XSRF-TOKEN, app.js schickt es als Header X-XSRF-TOKEN zurueck
                .csrf(csrf -> csrf.spa());
        return http.build();
    }

    // /oauth2/authorization/keycloak?register oeffnet direkt die Keycloak-Registrierung statt der Login-Maske
    private OAuth2AuthorizationRequestResolver registrationAwareResolver(ClientRegistrationRepository clients) {
        DefaultOAuth2AuthorizationRequestResolver delegate =
                new DefaultOAuth2AuthorizationRequestResolver(clients, AUTHORIZATION_BASE_URI);

        return new OAuth2AuthorizationRequestResolver() {
            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                return forRegistration(request, delegate.resolve(request));
            }

            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
                return forRegistration(request, delegate.resolve(request, clientRegistrationId));
            }

            // Keycloak 26.0 ignoriert prompt=create, daher der Keycloak-eigene Registrierungs-Endpunkt
            private OAuth2AuthorizationRequest forRegistration(HttpServletRequest request, OAuth2AuthorizationRequest original) {
                if (original == null || request.getParameter("register") == null) {
                    return original;
                }
                String registrationUri = original.getAuthorizationUri()
                        .replaceFirst("/protocol/openid-connect/auth$", "/protocol/openid-connect/registrations");
                return OAuth2AuthorizationRequest.from(original)
                        .authorizationUri(registrationUri)
                        .build();
            }
        };
    }

    // Meldet auch bei Keycloak ab (sonst waere man beim naechsten Klick sofort wieder eingeloggt)
    @Bean
    public LogoutSuccessHandler keycloakLogout(@Value("${motograph.keycloak.url}") String keycloakUrl,
                                               @Value("${motograph.keycloak.realm}") String realm,
                                               @Value("${spring.security.oauth2.client.registration.keycloak.client-id}") String clientId) {
        return (request, response, authentication) -> {
            String appUrl = ServletUriComponentsBuilder.fromContextPath(request).path("/").build().toUriString();
            UriComponentsBuilder logoutUrl = UriComponentsBuilder
                    .fromUriString(keycloakUrl + "/realms/" + realm + "/protocol/openid-connect/logout")
                    .queryParam("client_id", clientId)
                    .queryParam("post_logout_redirect_uri", appUrl);
            if (authentication != null && authentication.getPrincipal() instanceof OidcUser user) {
                logoutUrl.queryParam("id_token_hint", user.getIdToken().getTokenValue());
            }
            response.sendRedirect(logoutUrl.encode().build().toUriString());
        };
    }
}
