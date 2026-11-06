package com.vergibtnix.motograph.util;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.util.Arrays;
import java.util.Base64;

/**
 * Web Push nur mit JDK-Mitteln:
 * <ul>
 *   <li>Verschluesselung der Nachricht nach RFC 8291 (aes128gcm, RFC 8188)</li>
 *   <li>VAPID-Anmeldung beim Push-Dienst nach RFC 8292 (JWT mit ES256)</li>
 * </ul>
 */
public final class WebPushCrypto {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int RECORD_SIZE = 4096;
    private static final ECParameterSpec P256 = p256();

    private WebPushCrypto() {}

    public static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("P-256 wird nicht unterstuetzt", e);
        }
    }

    /** Unkomprimierter Punkt 0x04 || X || Y (65 Bytes), so wie Browser ihn als applicationServerKey erwarten */
    public static byte[] rawPublicKey(ECPublicKey key) {
        byte[] raw = new byte[65];
        raw[0] = 0x04;
        copyUnsigned(key.getW().getAffineX(), raw, 1);
        copyUnsigned(key.getW().getAffineY(), raw, 33);
        return raw;
    }

    public static ECPublicKey publicKeyFromRaw(byte[] raw) throws GeneralSecurityException {
        if (raw.length != 65 || raw[0] != 0x04) throw new InvalidKeyException("Kein unkomprimierter P-256-Schluessel");
        ECPoint point = new ECPoint(new BigInteger(1, Arrays.copyOfRange(raw, 1, 33)), new BigInteger(1, Arrays.copyOfRange(raw, 33, 65)));
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(point, P256));
    }

    public static PrivateKey privateKeyFromPkcs8(byte[] encoded) throws GeneralSecurityException {
        return KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(encoded));
    }

    public static ECPublicKey publicKeyFromX509(byte[] encoded) throws GeneralSecurityException {
        return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encoded));
    }

    /**
     * Verschluesselt payload fuer einen Browser (RFC 8291). Ergebnis ist der komplette HTTP-Body
     * inklusive Header (Salt, Record-Groesse, eigener oeffentlicher Schluessel).
     *
     * @param uaPublic oeffentlicher Schluessel des Browsers (p256dh, 65 Bytes)
     * @param authSecret Auth-Secret des Browsers (16 Bytes)
     */
    public static byte[] encrypt(byte[] payload, byte[] uaPublic, byte[] authSecret) throws GeneralSecurityException {
        return encrypt(payload, uaPublic, authSecret, generateKeyPair(), randomBytes(16));
    }

    /** Mit festem Schluessel und Salt (fuer Tests mit den Werten aus RFC 8291, Anhang A) */
    static byte[] encrypt(byte[] payload, byte[] uaPublic, byte[] authSecret, KeyPair serverKeys, byte[] salt)
            throws GeneralSecurityException {
        if (payload.length > RECORD_SIZE - 17 - 86) throw new IllegalArgumentException("Nachricht zu lang fuer Web Push");

        byte[] asPublic = rawPublicKey((ECPublicKey) serverKeys.getPublic());

        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(serverKeys.getPrivate());
        agreement.doPhase(publicKeyFromRaw(uaPublic), true);
        byte[] ecdhSecret = agreement.generateSecret();

        // IKM = HKDF(auth_secret, ecdh_secret, "WebPush: info" || 0x00 || ua_public || as_public, 32)
        byte[] keyInfo = concat("WebPush: info".getBytes(StandardCharsets.US_ASCII), new byte[]{0}, uaPublic, asPublic);
        byte[] ikm = hkdf(authSecret, ecdhSecret, keyInfo, 32);

        byte[] cek = hkdf(salt, ikm, concat("Content-Encoding: aes128gcm".getBytes(StandardCharsets.US_ASCII), new byte[]{0}), 16);
        byte[] nonce = hkdf(salt, ikm, concat("Content-Encoding: nonce".getBytes(StandardCharsets.US_ASCII), new byte[]{0}), 12);

        // Ein einziger Record: Nachricht + Trennbyte 0x02 (= letzter Record), keine Fuellbytes
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] ciphertext = cipher.doFinal(concat(payload, new byte[]{2}));

        ByteBuffer header = ByteBuffer.allocate(16 + 4 + 1 + asPublic.length);
        header.put(salt).putInt(RECORD_SIZE).put((byte) asPublic.length).put(asPublic);
        return concat(header.array(), ciphertext);
    }

    /**
     * VAPID-Header fuer den Push-Dienst: "vapid t=JWT, k=oeffentlicherSchluessel".
     *
     * @param audience Ursprung des Push-Endpunkts, z.B. https://fcm.googleapis.com
     * @param subject  Kontakt fuer den Betreiber des Push-Dienstes (mailto: oder https:)
     */
    public static String vapidAuthorization(String audience, String subject, long expiresAtEpochSecond,
                                            PrivateKey privateKey, ECPublicKey publicKey) throws GeneralSecurityException {
        String header = b64(("{\"typ\":\"JWT\",\"alg\":\"ES256\"}").getBytes(StandardCharsets.UTF_8));
        String claims = b64(("{\"aud\":\"" + jsonEscape(audience) + "\",\"exp\":" + expiresAtEpochSecond
                + ",\"sub\":\"" + jsonEscape(subject) + "\"}").getBytes(StandardCharsets.UTF_8));
        String unsigned = header + "." + claims;

        // JWT braucht die rohe Signatur r || s (je 32 Bytes), nicht DER
        Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(privateKey);
        signer.update(unsigned.getBytes(StandardCharsets.US_ASCII));
        String jwt = unsigned + "." + b64(signer.sign());
        return "vapid t=" + jwt + ", k=" + b64(rawPublicKey(publicKey));
    }

    public static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Browser liefern Base64url, manchmal mit Padding oder als normales Base64 */
    public static byte[] fromB64(String text) {
        String clean = text.trim().replace('+', '-').replace('/', '_').replace("=", "");
        return Base64.getUrlDecoder().decode(clean);
    }

    // ---------- Hilfen ----------

    /** HKDF-SHA256 (RFC 5869), Laenge hoechstens 32 Bytes (ein Block) */
    static byte[] hkdf(byte[] salt, byte[] ikm, byte[] info, int length) throws GeneralSecurityException {
        byte[] prk = hmac(salt, ikm);
        byte[] okm = hmac(prk, concat(info, new byte[]{1}));
        return Arrays.copyOf(okm, length);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }

    private static void copyUnsigned(BigInteger value, byte[] target, int offset) {
        byte[] bytes = value.toByteArray();
        int start = Math.max(0, bytes.length - 32);
        int length = bytes.length - start;
        System.arraycopy(bytes, start, target, offset + 32 - length, length);
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String jsonEscape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static ECParameterSpec p256() {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            return parameters.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("P-256 wird nicht unterstuetzt", e);
        }
    }
}
