package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One field-level conflict in the arbitration console. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ConflictView(
        UUID id,
        UUID ciId,
        String ciName,
        String ciType,
        String attrCode,
        List<CandidateView> candidates,
        String status,
        Map<String, Object> resolution,
        String resolvedBy,
        Instant resolvedAt,
        Instant createdAt) {

    public ConflictView {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }
}