package com.acme.cmdb.quality.app;

import com.acme.cmdb.quality.domain.GovernanceTask;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** Offset page of governance tasks. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TaskPage(List<GovernanceTask> items, int total, int limit, int offset) {

    public TaskPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}