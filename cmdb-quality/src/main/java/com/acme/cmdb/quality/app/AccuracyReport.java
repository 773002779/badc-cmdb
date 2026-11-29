package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/**
 * Accuracy metric of one period (FR-DQ-06).
 *
 * @param samples    sampled rows
 * @param checked    rows with a verification entry
 * @param correct    rows whose system value matched the actual value
 * @param rate       correct / checked, percent with one decimal
 * @param completion checked / samples, percent with one decimal
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AccuracyReport(
        String period,
        int samples,
        int checked,
        int correct,
        double rate,
        double completion,
        List<TypeAccuracy> byType) {

    public AccuracyReport {
        byType = byType == null ? List.of() : List.copyOf(byType);
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TypeAccuracy(String ciType, int samples, int checked, int correct,
                               double rate) {
    }
}