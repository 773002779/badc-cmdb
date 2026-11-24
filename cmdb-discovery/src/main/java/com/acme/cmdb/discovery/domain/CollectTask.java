package com.acme.cmdb.discovery.domain;

import java.time.Instant;
import java.util.Map;

/** One collection task ({@code collect_task}). */
public record CollectTask(
        long id,
        long accountId,
        String resourceType,
        String mode,
        String cronExpr,
        boolean enabled,
        Map<String, Object> config,
        Instant lastRunAt,
        Instant nextRunAt,
        Instant createdAt) {

    public static final String MODE_FULL = "full";
    public static final String MODE_INCR = "incr";
    public static final String MODE_EVENT = "event";

    public CollectTask {
        config = config == null ? Map.of() : Map.copyOf(config);
        mode = mode == null ? MODE_FULL : mode;
    }

    /** Region of this task; defaults to the first account region. */
    public String region(String fallback) {
        Object configured = config.get("region");
        return configured == null || configured.toString().isBlank()
                ? fallback : configured.toString();
    }

    public int intervalSeconds(int fallback) {
        Object configured = config.get("interval_seconds");
        if (configured instanceof Number number) {
            return Math.max(60, number.intValue());
        }
        return fallback;
    }
}