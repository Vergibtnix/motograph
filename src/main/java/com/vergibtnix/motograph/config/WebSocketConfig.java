package com.vergibtnix.motograph.config;

import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.service.CurrentUserService;
import com.vergibtnix.motograph.service.LiveRideService;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;

@Configuration
@EnableWebSocket
@EnableScheduling
public class WebSocketConfig implements WebSocketConfigurer {

    private final LiveRideSocketHandler handler;
    private final CurrentUserService currentUserService;
    private final LiveRideService liveRideService;

    public WebSocketConfig(LiveRideSocketHandler handler, CurrentUserService currentUserService, LiveRideService liveRideService) {
        this.handler = handler;
        this.currentUserService = currentUserService;
        this.liveRideService = liveRideService;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Ohne setAllowedOrigins sind nur Verbindungen von der eigenen Seite erlaubt (Schutz vor fremden Webseiten,
        // die das Session-Cookie mitbenutzen wollen). Angemeldet sein muss man laut SecurityConfig ohnehin.
        registry.addHandler(handler, "/ws/live").addInterceptors(new LiveRideHandshake());
    }

    /** Laeuft noch im HTTP-Request, daher ist der angemeldete Benutzer hier bekannt. */
    private class LiveRideHandshake implements HandshakeInterceptor {

        @Override
        public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                       WebSocketHandler wsHandler, Map<String, Object> attributes) {
            String ride = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams().getFirst("ride");
            Long rideId;
            try {
                rideId = Long.valueOf(ride);
            } catch (NumberFormatException e) {
                response.setStatusCode(HttpStatus.BAD_REQUEST);
                return false;
            }

            User me = currentUserService.getCurrentUser();
            if (!liveRideService.mayJoin(rideId, me)) {
                response.setStatusCode(HttpStatus.FORBIDDEN);
                return false;
            }

            attributes.put(LiveRideSocketHandler.ATTR_RIDE, rideId);
            attributes.put(LiveRideSocketHandler.ATTR_USER, me.getId());
            attributes.put(LiveRideSocketHandler.ATTR_NAME, me.getUsername());
            return true;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Exception exception) {
            // nichts zu tun
        }
    }
}
