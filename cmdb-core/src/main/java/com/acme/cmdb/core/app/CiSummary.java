package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.Ci;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Read model of one CI in a list/search result. Attributes are the raw stored
 * values; sensitive-attribute masking is applied in the web layer
 * ({@code FieldMasker}) so the same read model can serve future internal
 * consumers that have their own authorization context.
 */
public record CiSummary(
        UUID id,
        long typeId,
        String typeCode,
        String name,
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
        Instant updatedAt) {

    public CiSummary {
        attrs = attrs == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attrs));
        tags = tags == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(tags));
    }

    static CiSummary of(Ci ci, String typeCode, Map<String, String> tags) {
        return new CiSummary(ci.id(), ci.typeId(), typeCode, ci.name(), ci.status(), ci.env(),
                ci.ownerId(), ci.orgUnitId(), ci.attrs(), tags, ci.qualityScore(),
                ci.confidence(), ci.source(), ci.version(), ci.updatedAt());
    }
}