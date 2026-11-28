package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.ReconcileConflict;

import java.util.List;

/** Offset page of field-level conflicts. */
public record ConflictPage(List<ReconcileConflict> items, int total, int limit, int offset) {

    public ConflictPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}