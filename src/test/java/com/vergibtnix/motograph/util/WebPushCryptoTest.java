package com.vergibtnix.motograph.util;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPrivateKeySpec;
import java.util.Arrays;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class WebPushCryptoTest {

    private static final String PLAINTEXT = "When I grow up, I want to be a watermelon";

    /** Testvektor aus RFC 8291, Anhang A */
    @Test
    void matchesRfc8291Example() throws Exception {
        byte[] asPublic = WebPushCrypto.fromB64("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
        byte[] asPrivate = WebPushCrypto.fromB64("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw");
        byte[] uaPublic = WebPushCrypto.fromB64("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4");
        byte[] auth = WebPushCrypto.fromB64("BTBZMqHH6r4Tts7J_aSIgg");
        byte[] salt = WebPushCrypto.fromB64("DGv6ra1nlYgDCS1FRnbzlw");

        KeyPair server = new KeyPair(WebPushCrypto.publicKeyFromRaw(asPublic), privateKey(asPrivate));
        byte[] body = WebPushCrypto.encrypt(PLAINTEXT.getBytes(StandardCharsets.UTF_8), uaPublic, auth, server, salt);

        assertThat(WebPushCrypto.b64(body)).isEqualTo(
                "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN");
    }

    /** Gegenprobe: so entschluesselt ein Browser (mit seinem privaten Schluessel) */
    @Test
    void browserCanDecrypt() throws Exception {
        KeyPair browser = WebPushCrypto.generateKeyPair();
        byte[] uaPublic = WebPushCrypto.rawPublicKey((ECPublicKey) browser.getPublic());
        byte[] auth = new byte[16];
        new SecureRandom().nextBytes(auth);

        byte[] body = WebPushCrypto.encrypt("{\"title\":\"Hallo Ü\"}".getBytes(StandardCharsets.UTF_8), uaPublic, auth);

        ByteBuffer buffer = ByteBuffer.wrap(body);
        byte[] salt = new byte[16];
        buffer.get(salt);
        assertThat(buffer.getInt()).isEqualTo(4096);
        byte[] asPublic = new byte[buffer.get()];
        buffer.get(asPublic);
        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);

        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(browser.getPrivate());
        agreement.doPhase(WebPushCrypto.publicKeyFromRaw(asPublic), true);
        byte[] ecdh = agreement.generateSecret();
        byte[] ikm = hkdf(auth, ecdh, concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPublic, asPublic), 32);
        byte[] cek = hkdf(salt, ikm, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = hkdf(salt, ikm, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] plain = cipher.doFinal(ciphertext);

        assertThat(plain[plain.length - 1]).isEqualTo((byte) 2);
        assertThat(new String(plain, 0, plain.length - 1, StandardCharsets.UTF_8)).isEqualTo("{\"title\":\"Hallo Ü\"}");
    }

    @Test
    void vapidJwtIsVerifiableWithPublicKey() throws Exception {
        KeyPair keys = WebPushCrypto.generateKeyPair();
        String header = WebPushCrypto.vapidAuthorization("https://fcm.googleapis.com", "mailto:test@example.com",
                1_900_000_000L, keys.getPrivate(), (ECPublicKey) keys.getPublic());

        assertThat(header).startsWith("vapid t=").contains(", k=" + WebPushCrypto.b64(WebPushCrypto.rawPublicKey((ECPublicKey) keys.getPublic())));
        String jwt = header.substring("vapid t=".length(), header.indexOf(", k="));
        String[] parts = jwt.split("\\.");
        assertThat(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8))
                .isEqualTo("{\"aud\":\"https://fcm.googleapis.com\",\"exp\":1900000000,\"sub\":\"mailto:test@example.com\"}");

        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(keys.getPublic());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
    }

    @Test
    void rawPublicKeyRoundTrip() throws Exception {
        for (int i = 0; i < 20; i++) {
            ECPublicKey key = (ECPublicKey) WebPushCrypto.generateKeyPair().getPublic();
            byte[] raw = WebPushCrypto.rawPublicKey(key);
            assertThat(raw).hasSize(65);
            assertThat(WebPushCrypto.publicKeyFromRaw(raw).getW()).isEqualTo(key.getW());
        }
    }

    // ---------- Hilfen ----------

    private static PrivateKey privateKey(byte[] d) throws Exception {
        ECParameterSpec params = ((ECPublicKey) WebPushCrypto.generateKeyPair().getPublic()).getParams();
        return KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(new BigInteger(1, d), params));
    }

    private static byte[] hkdf(byte[] salt, byte[] ikm, byte[] info, int length) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        return Arrays.copyOf(mac.doFinal(concat(info, new byte[]{1})), length);
    }

    private static byte[] concat(byte[]... parts) {
        int length = Arrays.stream(parts).mapToInt(p -> p.length).sum();
        ByteBuffer buffer = ByteBuffer.allocate(length);
        for (byte[] part : parts) buffer.put(part);
        return buffer.array();
    }
}
