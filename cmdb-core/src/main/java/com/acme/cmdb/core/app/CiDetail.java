package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.Ci;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Read model of {@code GET /api/v1/cis/{id}} (API design 1.1 detail). */
public record CiDetail(
        UUID id,
        long typeId,
        String typeCode,
        String name,
        String uniqueKey,
        String status,
        String env,
        Long ownerId,
        Long orgUnitId,
        Map<String, Object> attrs,
        Map<String, String> tags,
        Integer qualityScore,
        BigDecimal confidence,
        String source,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public CiDetail {
        attrs = attrs == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attrs));
        tags = tags == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(tags));
    }

    static CiDetail of(Ci ci, String typeCode, Map<String, String> tags) {
        return new CiDetail(ci.id(), ci.typeId(), typeCode, ci.name(), ci.uniqueKey(),
                ci.status(), ci.env(), ci.ownerId(), ci.orgUnitId(), ci.attrs(), tags,
                ci.qualityScore(), ci.confidence(), ci.source(), ci.version(), ci.createdAt(),
                ci.updatedAt());
    }
}