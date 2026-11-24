package com.acme.cmdb.graph;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.UUID;

/** One path between two CIs: the node ids in order and the relationship types. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record PathView(List<UUID> nodeIds, List<String> edgeTypes) {

    public PathView {
        nodeIds = nodeIds == null ? List.of() : List.copyOf(nodeIds);
        edgeTypes = edgeTypes == null ? List.of() : List.copyOf(edgeTypes);
    }
}