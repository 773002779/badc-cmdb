package com.acme.cmdb.core.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One relation instance ({@code relation} table, DB design section 4).
 * {@code validTo == null} means active; expiry keeps the row for history and
 * frees the unique {@code (type_id, src_id, dst_id)} slot.
 */
public record Relation(
        UUID id,
        String tenantId,
        long typeId,
        UUID srcId,
        UUID dstId,
        String source,
        BigDecimal confidence,
        Map<String, Object> props,
        Instant validFrom,
        Instant validTo,
        String createdBy,
        Instant createdAt) {

    public static final String DEFAULT_TENANT = Ci.DEFAULT_TENANT;

    public Relation {
        tenantId = tenantId == null ? DEFAULT_TENANT : tenantId;
        confidence = confidence == null ? new BigDecimal("1.00") : confidence;
        props = props == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(props));
        validFrom = validFrom == null ? Instant.now() : validFrom;
        createdAt = createdAt == null ? validFrom : createdAt;
    }

    public boolean active() {
        return validTo == null;
    }

    public Map<String, Object> snapshot(String typeCode) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("id", id == null ? null : id.toString());
        snapshot.put("typeCode", typeCode);
        snapshot.put("typeId", typeId);
        snapshot.put("srcId", srcId == null ? null : srcId.toString());
        snapshot.put("dstId", dstId == null ? null : dstId.toString());
        snapshot.put("source", source);
        snapshot.put("confidence", confidence);
        snapshot.put("props", new LinkedHashMap<>(props));
        snapshot.put("validFrom", validFrom == null ? null : validFrom.toString());
        snapshot.put("validTo", validTo == null ? null : validTo.toString());
        return snapshot;
    }
}