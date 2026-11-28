package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/** Body of {@code POST /reconcile/conflicts/{id}/resolve}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ConflictResolveRequest(String decision, Integer candidateIndex, String comment) {
}