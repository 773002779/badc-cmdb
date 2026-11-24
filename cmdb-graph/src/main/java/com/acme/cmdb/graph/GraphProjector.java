package com.acme.cmdb.graph;

import com.acme.cmdb.core.app.CiProjectionSource;
import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.app.RelationService;
import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.domain.Relation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Projects outbox events into the graph store (M1 Task 5).
 *
 * <p>CI events carry the node snapshot of their own version in the payload, so
 * the projector never reads PostgreSQL per event and an older event is rejected
 * by the graph's version guard. Relation events carry both endpoints and the
 * relation type; expiry deletes the edge immediately.</p>
 *
 * <p>{@link #rebuildAll()} is the recovery path: it clears the graph and
 * replays every live CI and active relation from PostgreSQL. It must not run
 * concurrently with normal projection (M1 accepts this; Task 11 adds an
 * operational guard).</p>
 */
@Component
public class GraphProjector {

    private final GraphRepository graph;
    private final CiProjectionSource ciSource;
    private final java.util.function.Supplier<List<Relation>> relationSource;
    private final Function<Long, String> relTypeCodes;

    @Autowired
    public GraphProjector(GraphRepository graph, CiQueryService ciQueryService,
                          RelationService relationService) {
        this(graph, ciQueryService, relationService::allActive, relationService::typeCodeOf);
    }

    /** Test seam: no Spring context is needed to exercise projection logic. */
    public GraphProjector(GraphRepository graph, CiProjectionSource ciSource,
                          java.util.function.Supplier<List<Relation>> relationSource,
                          Function<Long, String> relTypeCodes) {
        this.graph = graph;
        this.ciSource = ciSource;
        this.relationSource = relationSource;
        this.relTypeCodes = relTypeCodes;
    }

    /**
     * @return true when the event type is recognised and projected; false for
     *         unrelated events (never an exception, so one bad event cannot stop
     *         the consumer loop)
     */
    public boolean project(OutboxEvent event) {
        if (event == null || event.eventType() == null) {
            return false;
        }
        return switch (event.eventType()) {
            case OutboxEvent.EVENT_CI_CREATED, OutboxEvent.EVENT_CI_UPDATED -> projectCi(event);
            case OutboxEvent.EVENT_RELATION_CREATED -> projectRelation(event);
            case OutboxEvent.EVENT_RELATION_EXPIRED -> projectRelationExpiry(event);
            default -> false;
        };
    }

    public RebuildResult rebuildAll() {
        graph.clear();
        int[] nodes = {0};
        ciSource.forEachCi(ci -> {
            graph.mergeCi(nodeOf(ci));
            nodes[0]++;
        });
        int edges = 0;
        for (Relation relation : relationSource.get()) {
            graph.mergeRelation(edgeOf(relation, relTypeCodes.apply(relation.typeId())));
            edges++;
        }
        return new RebuildResult(nodes[0], edges);
    }

    public boolean isDegraded() {
        return graph.isDegraded();
    }

    private boolean projectCi(OutboxEvent event) {
        Map<String, Object> payload = event.payload();
        String type = string(payload.get("type"));
        if (type == null) {
            // Pre-Task-5 events lacked the node snapshot; rebuild is required.
            return false;
        }
        UUID ciId = uuid(payload.getOrDefault("ciId", event.aggregateId()));
        Number version = number(payload.get("version"));
        graph.mergeCi(new GraphNode(ciId, type, string(payload.get("name")),
                string(payload.get("status")), string(payload.get("env")),
                instant(string(payload.get("updatedAt"))),
                version == null ? 1L : version.longValue()));
        return true;
    }

    private boolean projectRelation(OutboxEvent event) {
        Map<String, Object> payload = event.payload();
        String type = string(payload.get("type"));
        UUID src = uuid(payload.get("srcId"));
        UUID dst = uuid(payload.get("dstId"));
        UUID relationId = uuid(payload.getOrDefault("relationId", event.aggregateId()));
        if (type == null || src == null || dst == null || relationId == null) {
            return false;
        }
        graph.mergeRelation(new GraphEdge(relationId, type, src, dst,
                string(payload.get("source")), decimal(payload.get("confidence")),
                map(payload.get("props")), instant(string(payload.get("validFrom")))));
        return true;
    }

    private boolean projectRelationExpiry(OutboxEvent event) {
        UUID relationId = uuid(event.payload().getOrDefault("relationId", event.aggregateId()));
        if (relationId == null) {
            return false;
        }
        graph.deleteRelation(relationId);
        return true;
    }

    private static GraphNode nodeOf(CiSummary ci) {
        return new GraphNode(ci.id(), ci.typeCode(), ci.name(), ci.status(), ci.env(),
                ci.updatedAt(), ci.version());
    }

    private static GraphEdge edgeOf(Relation relation, String typeCode) {
        return new GraphEdge(relation.id(), typeCode, relation.srcId(), relation.dstId(),
                relation.source(), relation.confidence(), relation.props(), relation.validFrom());
    }

    private static String string(Object value) {
        return value == null ? null : value.toString();
    }

    private static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Number number(Object value) {
        if (value instanceof Number number) {
            return number;
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        if (value instanceof String text) {
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> map ? new LinkedHashMap<>((Map<String, Object>) map)
                : Map.of();
    }

    private static Instant instant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public record RebuildResult(int nodes, int edges) {
    }
}