package com.acme.cmdb.core.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One CI change-history row ({@code ci_history}).
 *
 * <p>{@code change_type} is {@code create/update/delete/merge/split} as defined
 * by the design; the before/after documents are the CI snapshots produced by
 * {@link Ci#snapshot(String, Map)}.</p>
 */
public record CiHistory(
        Long id,
        UUID ciId,
        String changeType,
        Map<String, Object> before,
        Map<String, Object> after,
        String operator,
        String source,
        String requestId,
        Instant createdAt) {

    public static final String CREATE = "create";
    public static final String UPDATE = "update";

    public CiHistory {
        before = before == null ? null : new LinkedHashMap<>(before);
        after = after == null ? null : new LinkedHashMap<>(after);
    }

    public static CiHistory of(UUID ciId, String changeType, Map<String, Object> before,
                               Map<String, Object> after, String operator, String source,
                               String requestId, Instant createdAt) {
        return new CiHistory(null, ciId, changeType, before, after, operator, source, requestId,
                createdAt);
    }
}