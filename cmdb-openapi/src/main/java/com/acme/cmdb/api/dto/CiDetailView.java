package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Detail payload of {@code GET /api/v1/cis/{id}} (API design 1.1). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CiDetailView(
        UUID id,
        String type,
        String name,
        String uniqueKey,
        String status,
        String env,
        Long ownerId,
        Long orgUnitId,
        Map<String, Object> attrs,
        Map<String, String> tags,
        List<String> masked,
        Integer qualityScore,
        BigDecimal confidence,
        String source,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public CiDetailView {
        attrs = attrs == null ? Map.of() : new LinkedHashMap<>(attrs);
        tags = tags == null ? Map.of() : new LinkedHashMap<>(tags);
        masked = masked == null ? List.of() : List.copyOf(masked);
    }
}