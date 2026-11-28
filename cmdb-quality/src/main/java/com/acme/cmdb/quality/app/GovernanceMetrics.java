package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

/**
 * SLA/throughput widget of the governance console.
 *
 * @param total               all tasks ever created
 * @param open                tasks not closed/ignored
 * @param overdue             open tasks past {@code due_at}
 * @param closed              tasks in status {@code closed}
 * @param closedRate          closed / (closed + open), percent with one decimal
 * @param avgResolutionHours  mean {@code closed_at - created_at}, one decimal
 * @param byStatus            task count per status
 * @param byPriority          active task count per priority
 * @param createdLastWeek    tasks created in the last 7 days
 * @param closedLastWeek     tasks closed in the last 7 days
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GovernanceMetrics(
        int total,
        int open,
        int overdue,
        int closed,
        double closedRate,
        double avgResolutionHours,
        Map<String, Integer> byStatus,
        Map<String, Integer> byPriority,
        int createdLastWeek,
        int closedLastWeek) {

    public GovernanceMetrics {
        byStatus = byStatus == null ? Map.of() : Map.copyOf(byStatus);
        byPriority = byPriority == null ? Map.of() : Map.copyOf(byPriority);
    }
}