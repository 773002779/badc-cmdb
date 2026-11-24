package com.acme.cmdb.discovery.app;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

/**
 * Short-lived proof that a connection test passed.
 *
 * <p>The token binds the tested credential fingerprint and an expiry with an
 * HMAC; the save endpoint refuses an account whose test token is missing,
 * expired or belongs to a different provider/account/region/credential set.
 * This makes "test before save" a server-side rule rather than a UI courtesy.</p>
 */
@Component
public class ConnectionTestTokenService {

    private static final String HMAC = "HmacSHA256";

    private final byte[] secret;
    private final long ttlSeconds;

    public ConnectionTestTokenService(DiscoveryProperties properties) {
        this.secret = properties.getTestTokenSecret().getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = properties.getTestTokenTtlSeconds();
    }

    public String issue(String fingerprint) {
        long expiresAt = Instant.now().getEpochSecond() + ttlSeconds;
        String payload = sha256Hex(fingerprint) + "|" + expiresAt;
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return encoded + "." + sign(encoded);
    }

    public boolean verify(String token, String fingerprint) {
        if (token == null || token.isBlank()) {
            return false;
        }
        int separator = token.lastIndexOf('.');
        if (separator <= 0 || separator == token.length() - 1) {
            return false;
        }
        String encoded = token.substring(0, separator);
        String signature = token.substring(separator + 1);
        if (!MessageDigest.isEqual(sign(encoded).getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        try {
            String payload = new String(Base64.getUrlDecoder().decode(encoded),
                    StandardCharsets.UTF_8);
            String[] parts = payload.split("\\|");
            if (parts.length != 2) {
                return false;
            }
            if (Instant.now().getEpochSecond() >= Long.parseLong(parts[1])) {
                return false;
            }
            return MessageDigest.isEqual(parts[0].getBytes(StandardCharsets.UTF_8),
                    sha256Hex(fingerprint).getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret, HMAC));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    static String sha256Hex(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}