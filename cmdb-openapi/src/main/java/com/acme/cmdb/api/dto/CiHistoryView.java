package com.acme.cmdb.api.dto;

import com.acme.cmdb.core.domain.CiHistory;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.Map;

/** One row of {@code GET /api/v1/cis/{id}/history}; snapshots are permission-filtered. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CiHistoryView(
        Long id,
        String changeType,
        Map<String, Object> before,
        Map<String, Object> after,
        String operator,
        String source,
        String requestId,
        Instant createdAt) {

    public static CiHistoryView of(CiHistory history, Map<String, Object> before,
                                   Map<String, Object> after) {
        return new CiHistoryView(history.id(), history.changeType(), before, after,
                history.operator(), history.source(), history.requestId(), history.createdAt());
    }
}