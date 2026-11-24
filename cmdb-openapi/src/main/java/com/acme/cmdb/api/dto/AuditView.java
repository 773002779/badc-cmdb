package com.acme.cmdb.api.dto;

import com.acme.cmdb.security.AuditWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;

/** One audit entry; before/after are rendered as JSON documents, not strings. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AuditView(
        Long id,
        String actor,
        String actorType,
        String action,
        String objectType,
        String objectId,
        Object before,
        Object after,
        String ip,
        String ua,
        String requestId,
        String hashPrev,
        String hashSelf,
        Instant createdAt) {

    public static AuditView of(AuditWriter.AuditRow row, ObjectMapper mapper) {
        return new AuditView(row.id(), row.actor(), row.actorType(), row.action(),
                row.objectType(), row.objectId(), parse(row.beforeJson(), mapper),
                parse(row.afterJson(), mapper), row.ip(), row.ua(), row.requestId(),
                row.hashPrev(), row.hashSelf(), row.createdAt());
    }

    private static Object parse(String json, ObjectMapper mapper) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return mapper.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }
}