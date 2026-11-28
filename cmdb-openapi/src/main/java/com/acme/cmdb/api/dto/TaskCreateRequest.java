package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.UUID;

/** Body of {@code POST /governance/tasks}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TaskCreateRequest(
        UUID issueId,
        UUID ciId,
        String title,
        String description,
        String assignee,
        String priority,
        Instant dueAt) {
}