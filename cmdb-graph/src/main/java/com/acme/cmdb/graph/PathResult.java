package com.acme.cmdb.graph;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** Path query result; {@code degraded} mirrors {@link TopologyView#degraded()}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PathResult(List<PathView> paths, boolean degraded) {

    public PathResult {
        paths = paths == null ? List.of() : List.copyOf(paths);
    }

    public static PathResult empty() {
        return new PathResult(List.of(), false);
    }

    public static PathResult unavailable() {
        return new PathResult(List.of(), true);
    }
}