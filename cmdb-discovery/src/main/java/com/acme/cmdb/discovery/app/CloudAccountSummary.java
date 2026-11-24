package com.acme.cmdb.discovery.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** API projection of {@code cloud_account}; the cipher is intentionally absent. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CloudAccountSummary(
        long id,
        String provider,
        String accountId,
        String alias,
        List<String> regions,
        String status,
        Instant lastCheckAt,
        Map<String, Object> lastCheckResult,
        Instant createdAt,
        int taskCount) {

    public CloudAccountSummary {
        regions = regions == null ? List.of() : List.copyOf(regions);
        lastCheckResult = lastCheckResult == null ? Map.of() : Map.copyOf(lastCheckResult);
    }
}