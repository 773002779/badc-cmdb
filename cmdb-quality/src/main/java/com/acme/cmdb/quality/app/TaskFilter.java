package com.acme.cmdb.quality.app;

import java.util.UUID;

/** Filters of {@code GET /governance/tasks}. */
public record TaskFilter(
        String status,
        String assignee,
        String priority,
        Boolean overdue,
        UUID ciId,
        int limit,
        int offset) {

    public TaskFilter {
        status = blankToNull(status);
        assignee = blankToNull(assignee);
        priority = blankToNull(priority);
        limit = Math.max(1, Math.min(limit, 200));
        offset = Math.max(0, offset);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}