package com.acme.cmdb.quality.domain;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;

/** Report subscription: recipients that receive each generated report. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ReportSubscriptionView(
        long id,
        String name,
        String periodType,
        String recipients,
        boolean enabled,
        String createdBy,
        Instant createdAt) {
}