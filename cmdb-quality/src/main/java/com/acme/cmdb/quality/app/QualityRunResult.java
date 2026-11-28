package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/** Result of one engine pass. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QualityRunResult(
        long runId,
        String scope,
        String trigger,
        int rules,
        int evaluated,
        int opened,
        int resolved,
        String status) {
}
