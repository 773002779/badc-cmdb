package com.acme.cmdb.graph;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/**
 * Result of a topology expansion. {@code truncated} means the node {@code limit}
 * was hit; {@code degraded} means the graph store was unavailable and the empty
 * result must be read as "graph unavailable", never as "no neighbours".
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record TopologyView(
        List<GraphNode> nodes,
        List<GraphEdge> edges,
        boolean truncated,
        boolean degraded) {

    public TopologyView {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        edges = edges == null ? List.of() : List.copyOf(edges);
    }

    public static TopologyView empty() {
        return new TopologyView(List.of(), List.of(), false, false);
    }

    public static TopologyView unavailable() {
        return new TopologyView(List.of(), List.of(), false, true);
    }
}