package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

/** Conflict page plus the status histogram used by the console tabs. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ConflictPageView(
        List<ConflictView> items,
        int total,
        int limit,
        int offset,
        Map<String, Integer> byStatus) {

    public ConflictPageView {
        items = items == null ? List.of() : List.copyOf(items);
        byStatus = byStatus == null ? Map.of() : Map.copyOf(byStatus);
    }
}