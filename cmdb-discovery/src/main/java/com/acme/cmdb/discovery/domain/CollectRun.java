package com.acme.cmdb.discovery.domain;

import java.time.Instant;
import java.util.Map;

/** One execution of a collection task ({@code collect_run}). */
public record CollectRun(
        long id,
        long taskId,
        String triggerType,
        Instant startedAt,
        Instant finishedAt,
        String status,
        Map<String, Object> stats,
        String error) {

    public static final String RUNNING = "running";
    public static final String SUCCESS = "success";
    public static final String PARTIAL = "partial";
    public static final String FAILED = "failed";

    public CollectRun {
        stats = stats == null ? Map.of() : Map.copyOf(stats);
    }
}