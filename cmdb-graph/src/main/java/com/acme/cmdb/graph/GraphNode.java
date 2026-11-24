package com.acme.cmdb.graph;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.UUID;

/** One {@code :CI} node projected into the graph. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GraphNode(
        UUID id,
        String type,
        String name,
        String status,
        String env,
        Instant updatedAt,
        long version) {
}