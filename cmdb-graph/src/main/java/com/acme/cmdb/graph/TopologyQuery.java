package com.acme.cmdb.graph;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Topology expansion parameters (API design 1.5). {@code direction} is one of
 * {@code in/out/both}; {@code relTypes} empty means every relationship type.
 */
public record TopologyQuery(
        UUID rootId,
        int depth,
        String direction,
        Set<String> relTypes,
        int limit) {

    public static final int DEFAULT_DEPTH = 2;
    public static final int DEFAULT_LIMIT = 500;
    public static final int MAX_LIMIT = 2000;

    public TopologyQuery {
        relTypes = relTypes == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(relTypes));
        direction = direction == null || direction.isBlank()
                ? "both" : direction.trim().toLowerCase();
    }

    public static TopologyQuery of(UUID rootId) {
        return new TopologyQuery(rootId, DEFAULT_DEPTH, "both", Set.of(), DEFAULT_LIMIT);
    }
}