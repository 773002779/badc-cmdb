package com.acme.cmdb.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

/**
 * Hash-chain formula of API design section 4.6:
 *
 * <pre>
 * hash_self = SHA256(hash_prev | actor | action | object_type | object_id |
 *                    canonical_json(before) | canonical_json(after) | created_at)
 * </pre>
 *
 * <p>{@code canonical_json} recursively sorts object keys, because PostgreSQL's
 * {@code jsonb} does not preserve insertion order. Hashing the canonical form
 * makes the chain verifiable after a round-trip through the database.</p>
 */
public final class AuditHasher {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private AuditHasher() {
    }

    public static String hash(String prevHash, String actor, String action, String objectType,
                              String objectId, String beforeJson, String afterJson,
                              Instant createdAt) {
        String canonical = String.join("|",
                nullToEmpty(prevHash),
                nullToEmpty(actor),
                nullToEmpty(action),
                nullToEmpty(objectType),
                nullToEmpty(objectId),
                canonicalJson(beforeJson),
                canonicalJson(afterJson),
                createdAt == null ? "" : String.valueOf(createdAt.toEpochMilli()));
        return sha256Hex(canonical);
    }

    public static String canonicalJson(String json) {
        if (json == null || json.isBlank()) {
            return "";
        }
        try {
            return writeCanonical(MAPPER.readTree(json));
        } catch (JsonProcessingException e) {
            // An audit payload that is not valid JSON is still hashed verbatim;
            // refusing to audit would be worse than losing canonicalization.
            return json;
        }
    }

    private static String writeCanonical(JsonNode node) {
        if (node.isObject()) {
            List<String> names = new ArrayList<>();
            node.fieldNames().forEachRemaining(names::add);
            Collections.sort(names);
            StringBuilder builder = new StringBuilder("{");
            for (int i = 0; i < names.size(); i++) {
                if (i > 0) {
                    builder.append(',');
                }
                String name = names.get(i);
                builder.append(quote(name)).append(':').append(writeCanonical(node.get(name)));
            }
            return builder.append('}').toString();
        }
        if (node.isArray()) {
            StringBuilder builder = new StringBuilder("[");
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    builder.append(',');
                }
                builder.append(writeCanonical(node.get(i)));
            }
            return builder.append(']').toString();
        }
        return node.toString();
    }

    private static String quote(String value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}