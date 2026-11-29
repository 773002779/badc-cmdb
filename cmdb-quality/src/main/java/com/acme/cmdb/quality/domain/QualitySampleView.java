package com.acme.cmdb.quality.domain;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.UUID;

/**
 * One accuracy sample ({@code quality_sample}, FR-DQ-06).
 *
 * <p>{@code verified} is {@code null} while pending; after verification it is
 * the server-side comparison result, not an operator-entered flag.</p>
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QualitySampleView(
        long id,
        String period,
        UUID ciId,
        String ciName,
        String ciType,
        String attrCode,
        Object systemValue,
        Object actualValue,
        Boolean verified,
        String note,
        Instant sampledAt,
        String verifiedBy,
        Instant verifiedAt) {

    @JsonProperty("status")
    public String status() {
        if (verifiedAt == null) {
            return "pending";
        }
        return Boolean.TRUE.equals(verified) ? "correct" : "incorrect";
    }
}