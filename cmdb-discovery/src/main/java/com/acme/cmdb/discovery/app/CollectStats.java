package com.acme.cmdb.discovery.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.LinkedHashMap;
import java.util.Map;

/** Outcome of one {@code CollectService.run} call, also stored in {@code collect_run.stats}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CollectStats(
        long runId,
        String status,
        int created,
        int updated,
        int unchanged,
        int failed,
        int missing,
        int relations) {

    public Map<String, Object> toMap() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("created", created);
        stats.put("updated", updated);
        stats.put("unchanged", unchanged);
        stats.put("failed", failed);
        stats.put("missing", missing);
        stats.put("relations", relations);
        return stats;
    }
}