package com.vergibtnix.motograph.config;

import com.vergibtnix.motograph.controller.AuthController;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.service.CurrentUserService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.filter.ForwardedHeaderFilter;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Hinter Caddy (scripts/https-setup.ps1) kommen Anfragen per HTTP an, der Browser sieht aber https://<PC-IP>:8443.
 * Login- und Logout-Weiterleitungen muessen diese Adresse verwenden, sonst landet das Handy nach dem Keycloak-Login
 * auf einer falschen Adresse. In der App registriert server.forward-headers-strategy=framework denselben Filter.
 */
@WebMvcTest(controllers = AuthController.class)
@Import({SecurityConfig.class, ForwardedHeadersTest.ProxyConfig.class})
class ForwardedHeadersTest {

    private static final String PUBLIC = "https://192.168.1.50:8443";

    @TestConfiguration
    static class ProxyConfig {
        @Bean
        FilterRegistrationBean<ForwardedHeaderFilter> forwardedHeaderFilter() {
            FilterRegistrationBean<ForwardedHeaderFilter> registration = new FilterRegistrationBean<>(new ForwardedHeaderFilter());
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }
    }

    @Autowired MockMvc mvc;
    @MockitoBean CurrentUserService currentUserService;

    /** So wie Caddy die Anfrage weiterreicht (gemessen mit caddy 2.8.4) */
    private static MockHttpServletRequestBuilder viaCaddy(MockHttpServletRequestBuilder request) {
        return request
                .header("Host", "192.168.1.50:8443")
                .header("X-Forwarded-Proto", "https")
                .header("X-Forwarded-Host", "192.168.1.50:8443")
                .header("X-Forwarded-For", "192.168.1.77");
    }

    private static String location(org.springframework.test.web.servlet.MvcResult result) {
        return URLDecoder.decode(result.getResponse().getHeader("Location"), StandardCharsets.UTF_8);
    }

    @Test
    void loginRedirectUriUsesPublicHttpsAddress() throws Exception {
        var result = mvc.perform(viaCaddy(get("/oauth2/authorization/keycloak")))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        assertThat(location(result)).contains("redirect_uri=" + PUBLIC + "/login/oauth2/code/keycloak");
    }

    @Test
    void logoutReturnsToPublicHttpsAddress() throws Exception {
        when(currentUserService.getCurrentUser()).thenReturn(new User("lucas", null, null));
        var login = oidcLogin();
        var me = mvc.perform(viaCaddy(get("/api/me")).with(login)).andExpect(status().isOk()).andReturn().getResponse();
        Cookie xsrf = me.getCookie("XSRF-TOKEN");
        String formToken = com.jayway.jsonpath.JsonPath.read(me.getContentAsString(), "$.csrfToken");

        var result = mvc.perform(viaCaddy(post("/logout")).with(login).cookie(xsrf).param("_csrf", formToken))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        assertThat(location(result)).contains("post_logout_redirect_uri=" + PUBLIC + "/");
    }
}
