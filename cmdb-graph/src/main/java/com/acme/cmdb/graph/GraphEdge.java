package com.acme.cmdb.graph;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** One projected relation edge; {@code type} is also the Neo4j relationship type. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GraphEdge(
        UUID relationId,
        String type,
        UUID srcId,
        UUID dstId,
        String source,
        BigDecimal confidence,
        Map<String, Object> props,
        Instant validFrom) {

    public GraphEdge {
        props = props == null ? Map.of() : new LinkedHashMap<>(props);
    }
}