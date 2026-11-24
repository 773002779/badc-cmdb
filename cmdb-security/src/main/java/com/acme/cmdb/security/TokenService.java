package com.acme.cmdb.security;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * Stateless HMAC-SHA256 bearer token: {@code base64url(userId|expEpoch)} +
 * "." + {@code base64url(hmac)}.
 *
 * <p>Stateless tokens avoid a session table and survive a restart; permissions
 * are still reloaded from the database on every request, so revocation only
 * needs a user status change. The payload intentionally carries no username or
 * permissions, keeping the token small and impossible to tamper with.</p>
 */
@Component
public class TokenService {

    private static final String HMAC = "HmacSHA256";

    private final byte[] secret;
    private final long ttlSeconds;

    public TokenService(SecurityProperties properties) {
        this.secret = properties.getTokenSecret().getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = properties.getTokenTtlSeconds();
    }

    public String issue(long userId) {
        long expiresAt = Instant.now().getEpochSecond() + ttlSeconds;
        String payload = userId + "|" + expiresAt;
        String encodedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return encodedPayload + "." + sign(encodedPayload);
    }

    public Optional<Claims> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        int separator = token.lastIndexOf('.');
        if (separator <= 0 || separator == token.length() - 1) {
            return Optional.empty();
        }
        String encodedPayload = token.substring(0, separator);
        String signature = token.substring(separator + 1);
        if (!MessageDigest.isEqual(sign(encodedPayload).getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        try {
            String payload = new String(Base64.getUrlDecoder().decode(encodedPayload),
                    StandardCharsets.UTF_8);
            String[] parts = payload.split("\\|");
            if (parts.length != 2) {
                return Optional.empty();
            }
            long userId = Long.parseLong(parts[0]);
            long expiresAt = Long.parseLong(parts[1]);
            if (Instant.now().getEpochSecond() >= expiresAt) {
                return Optional.empty();
            }
            return Optional.of(new Claims(userId, Instant.ofEpochSecond(expiresAt)));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    public long ttlSeconds() {
        return ttlSeconds;
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(secret, HMAC));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    public record Claims(long userId, Instant expiresAt) {
    }
}