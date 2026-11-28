package com.acme.cmdb.serviceview.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/** One node of a blueprint layer (a CI with the relation that put it there). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record BlueprintNode(
        java.util.UUID id,
        String type,
        String name,
        String status,
        String env,
        String relationType) {
}
