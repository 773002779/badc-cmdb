package com.acme.cmdb.quality.app;

/** Filters of {@code GET /quality/samples}. */
public record SampleFilter(String period, String ciType, String status, int limit, int offset) {

    public SampleFilter {
        period = blankToNull(period);
        ciType = blankToNull(ciType);
        status = blankToNull(status);
        limit = Math.max(1, Math.min(limit, 200));
        offset = Math.max(0, offset);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}