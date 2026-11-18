package com.vergibtnix.motograph.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vergibtnix.motograph.model.AppSetting;
import com.vergibtnix.motograph.model.PushSubscription;
import com.vergibtnix.motograph.model.User;
import com.vergibtnix.motograph.repository.AppSettingRepository;
import com.vergibtnix.motograph.repository.PushSubscriptionRepository;
import com.vergibtnix.motograph.util.WebPushCrypto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Push-Benachrichtigungen an installierte Motograph-Apps bzw. Browser (Web Push mit VAPID).
 * Die VAPID-Schluessel werden beim ersten Start erzeugt und in der Datenbank abgelegt, ausser sie sind
 * per motograph.push.public-key / private-key vorgegeben.
 */
@Service
public class PushService {

    /** title/body werden angezeigt, url beim Antippen geoeffnet, tag ersetzt aeltere Meldungen mit gleichem tag */
    public record Message(String title, String body, String url, String tag) {}

    public record SubscribeRequest(String endpoint, Keys keys) {
        public record Keys(String p256dh, String auth) {}
    }

    private static final Logger log = LoggerFactory.getLogger(PushService.class);
    private static final String KEY_PUBLIC = "vapid.public";
    private static final String KEY_PRIVATE = "vapid.private";
    private static final Duration TTL = Duration.ofHours(12);
    /** Durchsagen sind nach ein paar Minuten ueberholt */
    private static final Duration URGENT_TTL = Duration.ofMinutes(10);

    /**
     * Nur bekannte Push-Dienste: sonst koennte man den Server mit einer selbst gewaehlten "Endpoint"-URL
     * Anfragen an beliebige Adressen (auch im Heimnetz) schicken lassen.
     */
    private static final List<String> PUSH_HOST_SUFFIXES = List.of(
            "fcm.googleapis.com", "android.googleapis.com",   // Chrome, Edge (teils), Android
            "push.services.mozilla.com",                     // Firefox
            "push.apple.com",                                // Safari / iOS (web.push.apple.com)
            "notify.windows.com"                             // Edge unter Windows
    );

    private final PushSubscriptionRepository subscriptionRepository;
    private final AppSettingRepository settingRepository;
    private final CurrentUserService currentUserService;
    private final TransactionTemplate transactions;
    private final String subject;
    private final String configuredPublic;
    private final String configuredPrivate;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ExecutorService sender = Executors.newVirtualThreadPerTaskExecutor();

    private volatile ECPublicKey publicKey;
    private volatile PrivateKey privateKey;

    public PushService(PushSubscriptionRepository subscriptionRepository,
                       AppSettingRepository settingRepository,
                       CurrentUserService currentUserService,
                       TransactionTemplate transactions,
                       @Value("${motograph.push.subject:mailto:motograph@example.com}") String subject,
                       @Value("${motograph.push.public-key:}") String configuredPublic,
                       @Value("${motograph.push.private-key:}") String configuredPrivate) {
        this.subscriptionRepository = subscriptionRepository;
        this.settingRepository = settingRepository;
        this.currentUserService = currentUserService;
        this.transactions = transactions;
        this.subject = subject;
        this.configuredPublic = configuredPublic;
        this.configuredPrivate = configuredPrivate;
    }

    // ---------- Schluessel ----------

    /** Oeffentlicher VAPID-Schluessel (Base64url) fuer pushManager.subscribe({ applicationServerKey }) */
    public String publicKey() {
        ensureKeys();
        return WebPushCrypto.b64(WebPushCrypto.rawPublicKey(publicKey));
    }

    private synchronized void ensureKeys() {
        if (publicKey != null) return;
        try {
            if (!configuredPublic.isBlank() && !configuredPrivate.isBlank()) {
                publicKey = WebPushCrypto.publicKeyFromX509(Base64.getDecoder().decode(configuredPublic.trim()));
                privateKey = WebPushCrypto.privateKeyFromPkcs8(Base64.getDecoder().decode(configuredPrivate.trim()));
                return;
            }
            Optional<AppSetting> pub = settingRepository.findById(KEY_PUBLIC);
            Optional<AppSetting> priv = settingRepository.findById(KEY_PRIVATE);
            if (pub.isPresent() && priv.isPresent()) {
                publicKey = WebPushCrypto.publicKeyFromX509(Base64.getDecoder().decode(pub.get().getValue()));
                privateKey = WebPushCrypto.privateKeyFromPkcs8(Base64.getDecoder().decode(priv.get().getValue()));
                return;
            }
            KeyPair pair = WebPushCrypto.generateKeyPair();
            settingRepository.save(new AppSetting(KEY_PUBLIC, Base64.getEncoder().encodeToString(pair.getPublic().getEncoded())));
            settingRepository.save(new AppSetting(KEY_PRIVATE, Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded())));
            publicKey = (ECPublicKey) pair.getPublic();
            privateKey = pair.getPrivate();
            log.info("Neue VAPID-Schlüssel für Web Push erzeugt.");
        } catch (Exception e) {
            throw new IllegalStateException("VAPID-Schlüssel nicht lesbar", e);
        }
    }

    // ---------- Abos ----------

    @Transactional
    public void subscribe(SubscribeRequest request) {
        if (request == null || request.endpoint() == null || request.keys() == null
                || request.keys().p256dh() == null || request.keys().auth() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unvollständiges Push-Abo.");
        }
        validateEndpoint(request.endpoint());
        try {
            WebPushCrypto.publicKeyFromRaw(WebPushCrypto.fromB64(request.keys().p256dh()));
            if (WebPushCrypto.fromB64(request.keys().auth()).length != 16) throw new IllegalArgumentException();
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungültige Schlüssel im Push-Abo.");
        }

        User me = currentUserService.getCurrentUser();
        PushSubscription subscription = subscriptionRepository.findByEndpoint(request.endpoint())
                .orElseGet(() -> new PushSubscription(me, request.endpoint(), request.keys().p256dh(), request.keys().auth()));
        // Gleicher Browser, anderer Fahrer angemeldet: das Abo gehoert jetzt dem neuen
        subscription.setUser(me);
        subscription.setP256dh(request.keys().p256dh());
        subscription.setAuth(request.keys().auth());
        subscriptionRepository.save(subscription);
    }

    /** Nur das eigene Abo loeschen */
    @Transactional
    public void unsubscribe(String endpoint) {
        if (endpoint == null) return;
        User me = currentUserService.getCurrentUser();
        subscriptionRepository.findByEndpoint(endpoint)
                .filter(s -> Objects.equals(s.getUser().getId(), me.getId()))
                .ifPresent(subscriptionRepository::delete);
    }

    @Transactional(readOnly = true)
    public int countMine() {
        return subscriptionRepository.findByUserId(currentUserService.getCurrentUser().getId()).size();
    }

    static void validateEndpoint(String endpoint) {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungültiger Push-Endpunkt.");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean known = PUSH_HOST_SUFFIXES.stream().anyMatch(s -> host.equals(s) || host.endsWith("." + s));
        if (!"https".equals(uri.getScheme()) || uri.getPort() != -1 && uri.getPort() != 443 || !known || endpoint.length() > 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dieser Push-Dienst wird nicht unterstützt.");
        }
    }

    // ---------- Senden ----------

    /** Schickt die Nachricht im Hintergrund an alle Geraete der Fahrer. */
    public void sendToUsers(Collection<Long> userIds, Message message) {
        sendToUsers(userIds, message, false);
    }

    /**
     * urgent = sofort zustellen, auch wenn das Handy im Energiesparmodus ist (Durchsagen waehrend der Fahrt).
     * Solche Meldungen veralten schnell, daher auch nur kurz vorhalten.
     */
    public void sendToUsers(Collection<Long> userIds, Message message, boolean urgent) {
        if (userIds.isEmpty()) return;
        List<PushSubscription> subscriptions = subscriptionRepository.findByUserIdIn(new HashSet<>(userIds));
        if (subscriptions.isEmpty()) return;
        ensureKeys();

        byte[] payload;
        try {
            payload = mapper.writeValueAsBytes(message);
        } catch (Exception e) {
            log.warn("Push-Nachricht nicht serialisierbar", e);
            return;
        }
        for (PushSubscription subscription : subscriptions) {
            String endpoint = subscription.getEndpoint();
            String p256dh = subscription.getP256dh();
            String auth = subscription.getAuth();
            sender.submit(() -> deliver(endpoint, p256dh, auth, payload, urgent));
        }
    }

    private void deliver(String endpoint, String p256dh, String auth, byte[] payload, boolean urgent) {
        try {
            byte[] body = WebPushCrypto.encrypt(payload, WebPushCrypto.fromB64(p256dh), WebPushCrypto.fromB64(auth));
            URI uri = URI.create(endpoint);
            String audience = uri.getScheme() + "://" + uri.getHost();
            String authorization = WebPushCrypto.vapidAuthorization(audience, subject,
                    Instant.now().plus(Duration.ofHours(12)).getEpochSecond(), privateKey, publicKey);

            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", authorization)
                    .header("TTL", String.valueOf(urgent ? URGENT_TTL.toSeconds() : TTL.toSeconds()))
                    .header("Urgency", urgent ? "high" : "normal")
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            int status = response.statusCode();
            if (status == 404 || status == 410) {
                // Abo abgelaufen oder im Browser widerrufen
                transactions.executeWithoutResult(tx -> subscriptionRepository.deleteByEndpoint(endpoint));
                log.debug("Push-Abo entfernt ({}): {}", status, uri.getHost());
            } else if (status >= 400) {
                log.info("Push an {} abgelehnt: HTTP {} {}", uri.getHost(), status, response.body());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.info("Push an {} fehlgeschlagen: {}", endpoint.replaceAll("^(https://[^/]+).*", "$1"), e.toString());
        }
    }
}
