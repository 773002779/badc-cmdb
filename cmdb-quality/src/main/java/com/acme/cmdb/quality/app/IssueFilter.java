package com.acme.cmdb.quality.app;

import java.util.UUID;

/** Filters of the issue list (status defaults to {@code open}). */
public record IssueFilter(
        String status,
        String level,
        String dimension,
        UUID ciId,
        Long ruleId,
        int limit,
        int offset) {

    public IssueFilter {
        status = status == null || status.isBlank() ? "open" : status.trim();
        level = blankToNull(level);
        dimension = blankToNull(dimension);
        limit = Math.max(1, Math.min(limit, 200));
        offset = Math.max(0, offset);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
