package com.acme.cmdb.quality.app;

import com.acme.cmdb.quality.domain.GovernanceTask;
import com.acme.cmdb.quality.domain.GovernanceTaskEvent;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** One task with its full timeline. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TaskDetail(GovernanceTask task, List<GovernanceTaskEvent> events) {

    public TaskDetail {
        events = events == null ? List.of() : List.copyOf(events);
    }
}