package com.acme.cmdb.discovery.app;

import com.acme.cmdb.discovery.domain.CollectRun;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.Map;

/** One collect run enriched with task/account labels. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CollectRunSummary(
        long id,
        long taskId,
        long accountId,
        String provider,
        String accountCode,
        String resourceType,
        String triggerType,
        Instant startedAt,
        Instant finishedAt,
        String status,
        Map<String, Object> stats,
        String error) {

    public CollectRunSummary {
        stats = stats == null ? Map.of() : Map.copyOf(stats);
    }

    public static CollectRunSummary of(CollectRun run, long accountId, String provider,
                                       String accountCode, String resourceType) {
        return new CollectRunSummary(run.id(), run.taskId(), accountId, provider, accountCode,
                resourceType, run.triggerType(), run.startedAt(), run.finishedAt(),
                run.status(), run.stats(), run.error());
    }
}