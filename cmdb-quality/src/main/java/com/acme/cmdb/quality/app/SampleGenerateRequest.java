package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Body of {@code POST /quality/samples/generate}.
 *
 * @param period  {@code YYYY-MM}; defaults to the current month
 * @param perType stratum sample size; defaults to 84 (z=1.96, p=0.98, e=0.03)
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SampleGenerateRequest(String period, Integer perType) {
}