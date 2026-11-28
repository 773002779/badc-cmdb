package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.ReconcileConflict;

import java.util.List;
import java.util.UUID;

/**
 * Filters of the conflict console ({@code GET /reconcile/conflicts}).
 *
 * @param status conflict status, defaulting to {@code open}
 * @param ciId   optional CI scope
 */
public record ConflictFilter(String status, UUID ciId, int limit, int offset) {

    public ConflictFilter {
        status = status == null || status.isBlank() ? ReconcileConflict.STATUS_OPEN
                : status.trim();
        limit = Math.max(1, Math.min(limit, 200));
        offset = Math.max(0, offset);
    }
}