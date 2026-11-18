package com.vergibtnix.motograph.config;

import com.vergibtnix.motograph.controller.AuthController;
import com.vergibtnix.motograph.controller.GalleryController;
import com.vergibtnix.motograph.controller.GpxController;
import com.vergibtnix.motograph.controller.HomeController;
import com.vergibtnix.motograph.controller.PushController;
import com.vergibtnix.motograph.controller.RideController;
import com.vergibtnix.motograph.controller.RouteController;
import com.vergibtnix.motograph.controller.ShareController;
import com.vergibtnix.motograph.model.Route;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.service.*;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Prueft die Zugriffsregeln aus SecurityConfig mit der echten Keycloak-Registrierung aus application.properties
 * (ohne laufenden Keycloak: es werden nur Weiterleitungen geprueft).
 */
@WebMvcTest(controllers = {RouteController.class, ShareController.class, RideController.class, AuthController.class,
        GalleryController.class, GpxController.class, PushController.class, HomeController.class})
@Import(SecurityConfig.class)
class SecurityConfigTest {

    private static final String KEYCLOAK_REALM_URL = "http://localhost:8180/realms/motograph/protocol/openid-connect";

    @Autowired MockMvc mvc;

    @MockitoBean RouteService routeService;
    @MockitoBean RouteFeedbackService feedbackService;
    @MockitoBean RouteShareService shareService;
    @MockitoBean RideService rideService;
    @MockitoBean RideCommentService commentService;
    @MockitoBean RideCalendarService calendarService;
    @MockitoBean GalleryService galleryService;
    @MockitoBean GpxService gpxService;
    @MockitoBean PushService pushService;
    @MockitoBean CurrentUserService currentUserService;

    // ---------- Nicht angemeldet ----------

    @Test
    void anonymousApiCallGets401InsteadOfRedirect() throws Exception {
        mvc.perform(get("/api/routes"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/rides"))
                .andExpect(status().isUnauthorized());
    }

    /** Browser schicken beim Seitenaufruf Accept: text/html -> Weiterleitung zum Login */
    @Test
    void anonymousPageIsRedirectedToKeycloakLogin() throws Exception {
        for (String page : List.of("/app/map.html", "/app/rides.html", "/app/live.html")) {
            mvc.perform(get(page).accept(MediaType.TEXT_HTML))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/oauth2/authorization/keycloak"));
        }
    }

    /** Alles, was kein Seitenaufruf ist (Skripte, WebSocket-Handshake), bekommt ohne Login 401 */
    @Test
    void protectedScriptsAndLiveSocketNeedLogin() throws Exception {
        mvc.perform(get("/app/app.js")).andExpect(status().isUnauthorized());
        mvc.perform(get("/app/live.js")).andExpect(status().isUnauthorized());
        mvc.perform(get("/ws/live").param("ride", "1")
                        .header("Upgrade", "websocket").header("Connection", "Upgrade"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void loginStartsAtKeycloak() throws Exception {
        mvc.perform(get("/oauth2/authorization/keycloak"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith(KEYCLOAK_REALM_URL + "/auth?")))
                .andExpect(header().string("Location", containsString("client_id=motograph-app")));
    }

    @Test
    void registerOpensKeycloakRegistration() throws Exception {
        mvc.perform(get("/register"))
                .andExpect(redirectedUrl("/oauth2/authorization/keycloak?register"));

        mvc.perform(get("/oauth2/authorization/keycloak").param("register", ""))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith(KEYCLOAK_REALM_URL + "/registrations?")));
    }

    @Test
    void publicFilesAreReachableWithoutLogin() throws Exception {
        for (String path : List.of("/app/styles.css", "/app/share.html", "/app/share.js",
                "/app/gallery.html", "/app/gallery.js", "/app/ui.css",
                "/app/welcome.html", "/app/impressum.html", "/app/datenschutz.html",
                "/app/assets/fonts/inter-latin-wght-normal.woff2",
                "/app/manifest.webmanifest", "/app/sw.js", "/app/icons/icon-192.png")) {
            mvc.perform(get(path)).andExpect(status().isOk());
        }
    }

    @Test
    void startPageShowsWelcomeForGuestsAndDashboardForRiders() throws Exception {
        mvc.perform(get("/").accept(MediaType.TEXT_HTML))
                .andExpect(redirectedUrl("/app/welcome.html"));
        mvc.perform(get("/").with(oidcLogin()).accept(MediaType.TEXT_HTML))
                .andExpect(redirectedUrl("/app/index.html"));
    }

    // ---------- Geteilte Routen ----------

    @Test
    void sharedRouteIsPublicAndDoesNotLeakOwnerEmail() throws Exception {
        Route route = new Route("Pässe-Runde", 182.4, 3100, new User("anna", "anna@example.org", "geheim"));
        route.setGeometryJson("[[11.0,47.0],[11.1,47.1]]");
        when(shareService.findShared("abc123")).thenReturn(Optional.of(route));

        mvc.perform(get("/api/share/abc123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Pässe-Runde"))
                .andExpect(jsonPath("$.sharedBy").value("anna"))
                .andExpect(content().string(not(containsString("anna@example.org"))))
                .andExpect(content().string(not(containsString("geheim"))));
    }

    @Test
    void unknownShareTokenGives404() throws Exception {
        when(shareService.findShared("nope")).thenReturn(Optional.empty());

        mvc.perform(get("/api/share/nope"))
                .andExpect(status().isNotFound());
    }

    @Test
    void galleryAndSharedGpxArePublic() throws Exception {
        when(galleryService.search(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        mvc.perform(get("/api/gallery").param("q", "tegernsee")).andExpect(status().isOk());

        Route route = new Route("Runde", 10, 0, null);
        when(shareService.findShared("abc123")).thenReturn(Optional.of(route));
        when(gpxService.export(route)).thenReturn("<gpx/>");
        mvc.perform(get("/api/share/abc123/gpx"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString("Runde.gpx")));
    }

    @Test
    void ownGpxExportCommentsCalendarAndPushNeedLogin() throws Exception {
        for (String path : List.of("/api/routes/1/gpx", "/api/rides/1/comments", "/api/rides/1/calendar.ics", "/api/push",
                "/api/presence", "/api/presence/settings", "/api/presence/people")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(gpxService, commentService, calendarService, pushService);
    }

    @Test
    void publishingNeedsLogin() throws Exception {
        mvc.perform(put("/api/routes/1/publish").contentType(MediaType.APPLICATION_JSON).content("{\"published\":true}"))
                .andExpect(status().is4xxClientError());
        verifyNoInteractions(shareService);
    }

    @Test
    void creatingAShareLinkNeedsLogin() throws Exception {
        mvc.perform(post("/api/routes/1/share"))
                .andExpect(status().is4xxClientError());
        verifyNoInteractions(shareService);
    }

    // ---------- Angemeldet ----------

    @Test
    void loggedInUserCanReadApi() throws Exception {
        when(routeService.getAllRoutes()).thenReturn(List.of());

        mvc.perform(get("/api/routes").with(oidcLogin()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    @Test
    void changingRequestWithoutCsrfTokenIsRejected() throws Exception {
        mvc.perform(post("/api/rides").with(oidcLogin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Test\"}"))
                .andExpect(status().isForbidden());
    }

    // Bewusst ohne csrf() aus spring-security-test: das tauscht im gemeinsamen Kontext das Token-Repository aus
    // und veraendert damit auch andere Tests. Stattdessen genau der Ablauf aus app.js.

    /** Was app.js beim Start macht: /api/me liefert Cookie XSRF-TOKEN und (fuer das Logout-Formular) csrfToken */
    private record Csrf(Cookie cookie, String formToken) {}

    private Csrf fetchCsrf(org.springframework.test.web.servlet.request.RequestPostProcessor login) throws Exception {
        when(currentUserService.getCurrentUser()).thenReturn(new User("lucas", "lucas@example.org", null));
        var response = mvc.perform(get("/api/me").with(login))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("lucas"))
                .andReturn().getResponse();
        Cookie cookie = response.getCookie("XSRF-TOKEN");
        assertThat(cookie).as("Cookie XSRF-TOKEN").isNotNull();
        String formToken = com.jayway.jsonpath.JsonPath.read(response.getContentAsString(), "$.csrfToken");
        return new Csrf(cookie, formToken);
    }

    /** fetchJson schickt den Cookie-Wert als Header X-XSRF-TOKEN */
    @Test
    void csrfCookieFromApiMeIsAcceptedAsHeader() throws Exception {
        var login = oidcLogin();
        Csrf csrf = fetchCsrf(login);

        mvc.perform(post("/api/rides").with(login)
                        .cookie(csrf.cookie()).header("X-XSRF-TOKEN", csrf.cookie().getValue())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Test\",\"startsAt\":1800000000000}"))
                .andExpect(status().isOk());
    }

    @Test
    void wrongCsrfHeaderIsRejected() throws Exception {
        var login = oidcLogin();
        Csrf csrf = fetchCsrf(login);

        mvc.perform(post("/api/rides").with(login)
                        .cookie(csrf.cookie()).header("X-XSRF-TOKEN", "gefaelscht")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    /** Abmelden-Knopf: POST /logout mit _csrf aus /api/me -> weiter zum Keycloak-Logout */
    @Test
    void logoutAlsoLogsOutAtKeycloak() throws Exception {
        var login = oidcLogin();
        Csrf csrf = fetchCsrf(login);

        mvc.perform(post("/logout").with(login).cookie(csrf.cookie()).param("_csrf", csrf.formToken()))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", startsWith(KEYCLOAK_REALM_URL + "/logout?")))
                .andExpect(header().string("Location", containsString("client_id=motograph-app")))
                .andExpect(header().string("Location", containsString("id_token_hint=")))
                .andExpect(header().string("Location", containsString("post_logout_redirect_uri=")));
    }

    @Test
    void logoutWithoutCsrfTokenIsRejected() throws Exception {
        mvc.perform(post("/logout").with(oidcLogin()))
                .andExpect(status().isForbidden());
    }
}
