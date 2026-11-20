package com.acme.cmdb.core.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A field-level conflict awaiting reconciliation ({@code reconcile_conflict}).
 *
 * <p>Created when the candidate set still disagrees after authority,
 * confidence and timestamp arbitration (design 4.2 step 4). The current value
 * is kept untouched and every candidate is stored for a later manual or
 * automatic resolution.</p>
 */
public record ReconcileConflict(
        UUID id,
        UUID ciId,
        String attrCode,
        List<Candidate> candidates,
        String status,
        Map<String, Object> resolution,
        String resolvedBy,
        Instant resolvedAt,
        Instant createdAt) {

    public static final String STATUS_OPEN = "open";

    public ReconcileConflict {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        status = status == null ? STATUS_OPEN : status;
        resolution = resolution == null ? null : new java.util.LinkedHashMap<>(resolution);
    }

    public static ReconcileConflict open(UUID ciId, String attrCode, List<Candidate> candidates,
                                         Instant createdAt) {
        return new ReconcileConflict(UuidV7.generate(), ciId, attrCode, candidates, STATUS_OPEN,
                null, null, null, createdAt);
    }
}