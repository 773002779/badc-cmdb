package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.LocalDate;

/**
 * Body of {@code POST /quality/reports/generate}.
 *
 * @param periodType {@code daily} or {@code weekly}
 * @param date       any date inside the period; defaults to today (a weekly
 *                   report covers the Monday–Sunday week containing it)
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ReportGenerateRequest(String periodType, LocalDate date) {
}