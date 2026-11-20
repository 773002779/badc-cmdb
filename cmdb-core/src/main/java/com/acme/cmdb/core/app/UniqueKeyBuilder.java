package com.acme.cmdb.core.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Builds the stable identity string of a CI (API design 4.1).
 *
 * <p>Cloud resources use
 * {@code provider:account:region:type:resourceId}. Every component is trimmed
 * and lower-cased, and a component may not contain {@code :} (it is the
 * separator). Manual CIs use {@code manual:<namespace>:<code>}; agent-only hosts
 * use {@code machine:<machine_id>}. When the result would exceed 512 characters
 * a readable prefix is kept and the first 32 hex characters of the SHA-256 of the
 * full key are appended, so the column limit is always respected while the key
 * stays debuggable.</p>
 *
 * <p><strong>An IP address is never used to derive an identity.</strong> IPs are
 * attributes/indexes only (IP drift and NAT would otherwise merge distinct
 * hosts).</p>
 */
@Component
public class UniqueKeyBuilder {

    /** {@code ci.unique_key VARCHAR(512)}. */
    public static final int MAX_LENGTH = 512;

    private static final String SEPARATOR = ":";
    private static final int HASH_HEX_LENGTH = 32;
    private static final int PREFIX_LENGTH = MAX_LENGTH - HASH_HEX_LENGTH - SEPARATOR.length();

    /** {@code provider:account:region:type:resourceId}, lower-case and trimmed. */
    public String buildUniqueKey(String provider, String account, String region, String type,
                                 String resourceId) {
        return truncate(component(provider, "provider")
                + SEPARATOR + component(account, "account")
                + SEPARATOR + component(region, "region")
                + SEPARATOR + component(type, "type")
                + SEPARATOR + component(resourceId, "resourceId"));
    }

    /** {@code manual:<namespace>:<code>} for a CI maintained by humans. */
    public String manual(String namespace, String code) {
        return truncate("manual" + SEPARATOR + component(namespace, "namespace")
                + SEPARATOR + component(code, "code"));
    }

    /** {@code machine:<machine_id>} for a host only known through its machine id. */
    public String machine(String machineId) {
        return truncate("machine" + SEPARATOR + component(machineId, "machineId"));
    }

    /**
     * Normalizes a key supplied by a caller: trimmed, lower-cased and shortened
     * with the SHA-256 suffix if it exceeds {@value #MAX_LENGTH} characters.
     *
     * @throws CmdbException {@code CMDB-4001} when the key is blank
     */
    public String normalize(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "uniqueKey is required");
        }
        return truncate(raw.trim().toLowerCase(Locale.ROOT));
    }

    private static String component(String value, String field) {
        String normalized = value == null ? null : value.trim().toLowerCase(Locale.ROOT);
        if (normalized == null || normalized.isEmpty()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "unique key component '" + field + "' is required");
        }
        if (normalized.indexOf(':') >= 0) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "unique key component '" + field + "' must not contain ':'");
        }
        return normalized;
    }

    private static String truncate(String key) {
        if (key.length() <= MAX_LENGTH) {
            return key;
        }
        String prefix = key.substring(0, PREFIX_LENGTH);
        return prefix + SEPARATOR + sha256Hex(key).substring(0, HASH_HEX_LENGTH);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}