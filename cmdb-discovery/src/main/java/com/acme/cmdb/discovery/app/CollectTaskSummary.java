package com.acme.cmdb.discovery.app;

import com.acme.cmdb.discovery.domain.CollectTask;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.Map;

/** A collect task enriched with its account and latest run for the admin UI. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CollectTaskSummary(
        long id,
        long accountId,
        String provider,
        String accountCode,
        String accountAlias,
        String resourceType,
        String mode,
        String cronExpr,
        boolean enabled,
        Map<String, Object> config,
        Instant lastRunAt,
        Instant nextRunAt,
        Instant createdAt,
        String lastRunStatus,
        Map<String, Object> lastRunStats) {

    public CollectTaskSummary {
        config = config == null ? Map.of() : Map.copyOf(config);
        lastRunStats = lastRunStats == null ? Map.of() : Map.copyOf(lastRunStats);
    }

    public static CollectTaskSummary of(CollectTask task, String provider, String accountCode,
                                        String accountAlias, String lastStatus,
                                        Map<String, Object> lastStats) {
        return new CollectTaskSummary(task.id(), task.accountId(), provider, accountCode,
                accountAlias, task.resourceType(), task.mode(), task.cronExpr(), task.enabled(),
                task.config(), task.lastRunAt(), task.nextRunAt(), task.createdAt(), lastStatus,
                lastStats);
    }
}