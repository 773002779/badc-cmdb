package com.acme.cmdb.core.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Builds the stable identity string of a CI (API design 4.1).
 *
 * <p>Cloud resources use
 * {@code provider:account:region:type:resourceId}. Every component is
 * NFC-normalized, stripped of all Unicode whitespace (including NBSP and
 * U+3000) and lower-cased; a component may not contain {@code :} (it is the
 * separator). Manual CIs use {@code manual:<namespace>:<code>}; agent-only hosts
 * use {@code machine:<machine_id>}. When the result would exceed 512 code
 * points a readable prefix is kept and the first 32 hex characters of the
 * SHA-256 of the full key are appended (truncation always happens on a code
 * point boundary).</p>
 *
 * <p><strong>An IP address is never used to derive an identity:</strong> the
 * {@code type} segment {@code ip}/{@code address} is rejected outright, and IPs
 * are attributes/indexes only (IP drift and NAT would otherwise merge distinct
 * hosts).</p>
 */
@Component
public class UniqueKeyBuilder {

    /** {@code ci.unique_key VARCHAR(512)}, measured in code points. */
    public static final int MAX_LENGTH = 512;

    private static final String SEPARATOR = ":";
    private static final int HASH_HEX_LENGTH = 32;
    private static final int PREFIX_CODE_POINTS = MAX_LENGTH - HASH_HEX_LENGTH - SEPARATOR.length();

    /** {@code provider:account:region:type:resourceId}, NFC/lower-case/trimmed. */
    public String buildUniqueKey(String provider, String account, String region, String type,
                                 String resourceId) {
        String key = component(provider, "provider")
                + SEPARATOR + component(account, "account")
                + SEPARATOR + component(region, "region")
                + SEPARATOR + component(type, "type")
                + SEPARATOR + component(resourceId, "resourceId");
        assertNotIpType(key);
        return truncate(key);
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
     * Normalizes a key supplied by a caller: NFC-normalized, all Unicode
     * whitespace removed, lower-cased, IP types rejected and shortened with the
     * SHA-256 suffix if it exceeds {@value #MAX_LENGTH} code points.
     *
     * @throws CmdbException {@code CMDB-4001} when the key is blank or uses an
     *                       IP type segment
     */
    public String normalize(String raw) {
        String normalized = strip(raw);
        if (normalized.isEmpty()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "uniqueKey is required");
        }
        normalized = normalized.toLowerCase(Locale.ROOT);
        assertNotIpType(normalized);
        return truncate(normalized);
    }

    private static String component(String value, String field) {
        String normalized = strip(value);
        if (normalized.isEmpty()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "unique key component '" + field + "' is required");
        }
        if (normalized.indexOf(':') >= 0) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "unique key component '" + field + "' must not contain ':'");
        }
        return normalized.toLowerCase(Locale.ROOT);
    }

    /** NFC-normalizes and removes every Unicode whitespace code point. */
    private static String strip(String value) {
        if (value == null) {
            return "";
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFC);
        StringBuilder stripped = new StringBuilder(normalized.length());
        normalized.codePoints()
                .filter(codePoint -> !Character.isWhitespace(codePoint)
                        && !Character.isSpaceChar(codePoint))
                .forEach(stripped::appendCodePoint);
        return stripped.toString();
    }

    private static void assertNotIpType(String key) {
        String[] parts = key.split(SEPARATOR, -1);
        if (parts.length < 4) {
            return;
        }
        String type = parts[3];
        if ("ip".equals(type) || "address".equals(type)) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "unique key type segment must not be 'ip' or 'address': " + key);
        }
    }

    private static String truncate(String key) {
        int codePoints = key.codePointCount(0, key.length());
        if (codePoints <= MAX_LENGTH) {
            return key;
        }
        int prefixEnd = key.offsetByCodePoints(0, PREFIX_CODE_POINTS);
        return key.substring(0, prefixEnd) + SEPARATOR + sha256Hex(key).substring(0, HASH_HEX_LENGTH);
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