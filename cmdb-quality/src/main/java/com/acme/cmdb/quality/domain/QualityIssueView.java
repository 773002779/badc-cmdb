package com.acme.cmdb.quality.domain;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One rule violation attached to a CI ({@code quality_issue}). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QualityIssueView(
        UUID id,
        long ruleId,
        String ruleCode,
        String ruleName,
        String dimension,
        String level,
        UUID ciId,
        String ciName,
        String ciType,
        String message,
        Map<String, Object> detail,
        String status,
        Instant firstSeenAt,
        Instant lastSeenAt,
        Instant resolvedAt) {

    public QualityIssueView {
        detail = detail == null ? Map.of() : Map.copyOf(detail);
    }
}
