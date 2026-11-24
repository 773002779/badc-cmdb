package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** List envelope of API design 0.2: {@code {items, next_cursor, has_more}}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CiPageView<T>(List<T> items, String nextCursor, boolean hasMore) {

    public CiPageView {
        items = items == null ? List.of() : List.copyOf(items);
    }
}