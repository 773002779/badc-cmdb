package com.acme.cmdb.quality.domain;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/** A frozen daily/weekly quality report (FR-DQ-08). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QualityReportView(
        long id,
        String periodType,
        LocalDate periodStart,
        LocalDate periodEnd,
        Instant generatedAt,
        Map<String, Object> payload) {

    public QualityReportView {
        payload = payload == null ? Map.of() : Map.copyOf(payload);
    }
}