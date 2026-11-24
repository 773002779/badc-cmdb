package com.acme.cmdb.core.app;

import java.util.List;

/**
 * One cursor page of CIs. {@code nextCursor} is {@code null} on the last page;
 * {@code hasMore} mirrors the presence of a next cursor (API design 0.4).
 */
public record CiPage(List<CiSummary> items, String nextCursor, boolean hasMore) {

    public CiPage {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public static CiPage empty() {
        return new CiPage(List.of(), null, false);
    }
}