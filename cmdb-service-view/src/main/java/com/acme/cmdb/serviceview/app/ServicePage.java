package com.acme.cmdb.serviceview.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** One cursor page of the service catalogue. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ServicePage(List<ServiceCard> items, String nextCursor, boolean hasMore) {

    public ServicePage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
