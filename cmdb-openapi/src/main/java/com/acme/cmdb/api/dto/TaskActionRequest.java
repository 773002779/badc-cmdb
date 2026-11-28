package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/** Body of every {@code POST /governance/tasks/{id}/...} transition. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TaskActionRequest(String assignee, String comment, Boolean passed) {
}