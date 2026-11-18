package com.vergibtnix.motograph.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.service.LiveRideService;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /ws/live?ride={id}: Fahrer schicken {"type":"pos","lat":..,"lng":..,"speed":..,"heading":..,"accuracy":..}
 * und bekommen bei jeder Aenderung den Stand der ganzen Gruppe (LiveRideService.Snapshot).
 * Der Organisator kann ausserdem {"type":"rally","lat":..,"lng":..,"label":".."} bzw. {"type":"rally-clear"} schicken,
 * sowie Durchsagen {"type":"notice","kind":"accident","text":".."} / {"type":"notice-clear"}.
 * Alle bestaetigen Durchsagen mit {"type":"notice-ack","id":..}.
 * Wer mitmachen darf, prueft LiveRideHandshake schon beim Verbindungsaufbau.
 */
@Component
public class LiveRideSocketHandler extends TextWebSocketHandler {

    static final String ATTR_RIDE = "rideId";
    static final String ATTR_USER = "userId";
    static final String ATTR_NAME = "username";

    private static final int MAX_MESSAGE_CHARS = 1024;
    private static final long MIN_INTERVAL_MS = 1000;

    private final LiveRideService liveRideService;
    private final ObjectMapper mapper = new ObjectMapper();
    /** Original-Session -> thread-sichere Huelle (mehrere Threads senden gleichzeitig) */
    private final Map<String, WebSocketSession> decorated = new ConcurrentHashMap<>();
    private final Map<String, Long> lastPosition = new ConcurrentHashMap<>();

    public LiveRideSocketHandler(LiveRideService liveRideService) {
        this.liveRideService = liveRideService;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        WebSocketSession safe = new ConcurrentWebSocketSessionDecorator(session, 5000, 256 * 1024);
        decorated.put(session.getId(), safe);
        liveRideService.join(rideId(session), safe, userId(session), (String) session.getAttributes().get(ATTR_NAME));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        String payload = message.getPayload();
        if (payload.length() > MAX_MESSAGE_CHARS) return;

        JsonNode json = mapper.readTree(payload);
        String type = json.path("type").asText();

        // Sammelpunkt: nur der Tourguide, LiveRideService prueft das
        if ("rally".equals(type)) {
            if (json.path("lat").isNumber() && json.path("lng").isNumber()) {
                liveRideService.setRally(rideId(session), userId(session), json.get("lat").asDouble(),
                        json.get("lng").asDouble(), json.path("label").asText(null));
            }
            return;
        }
        if ("rally-clear".equals(type)) {
            liveRideService.clearRally(rideId(session), userId(session));
            return;
        }
        // Durchsagen: senden/aufheben nur der Organisator, bestaetigen alle
        if ("notice".equals(type)) {
            liveRideService.sendNotice(rideId(session), userId(session),
                    json.path("kind").asText(null), json.path("text").asText(null));
            return;
        }
        if ("notice-ack".equals(type)) {
            if (json.path("id").canConvertToLong()) {
                liveRideService.ackNotice(rideId(session), userId(session), json.get("id").asLong());
            }
            return;
        }
        if ("notice-clear".equals(type)) {
            liveRideService.clearNotice(rideId(session), userId(session));
            return;
        }
        if (!"pos".equals(type)) return;

        // Handys schicken teils mehrere Positionen pro Sekunde -> drosseln
        long now = System.currentTimeMillis();
        Long last = lastPosition.get(session.getId());
        if (last != null && now - last < MIN_INTERVAL_MS) return;
        lastPosition.put(session.getId(), now);

        if (!json.path("lat").isNumber() || !json.path("lng").isNumber()) return;
        liveRideService.position(rideId(session), userId(session),
                json.get("lat").asDouble(), json.get("lng").asDouble(),
                optional(json, "speed"), optional(json, "heading"), optional(json, "accuracy"));
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        WebSocketSession safe = decorated.remove(session.getId());
        lastPosition.remove(session.getId());
        liveRideService.leave(rideId(session), safe != null ? safe : session, userId(session));
    }

    private static Long rideId(WebSocketSession session) {
        return (Long) session.getAttributes().get(ATTR_RIDE);
    }

    private static Long userId(WebSocketSession session) {
        return (Long) session.getAttributes().get(ATTR_USER);
    }

    private static Double optional(JsonNode json, String field) {
        JsonNode value = json.path(field);
        return value.isNumber() ? value.asDouble() : null;
    }
}
