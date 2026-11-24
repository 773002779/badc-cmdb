package com.acme.cmdb.graph;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Topology/path queries with graceful degradation (M1 Task 6).
 *
 * <p>Validation errors are client errors ({@code CMDB-4001}); an unreachable
 * graph store is never a 500 — the result is marked {@code degraded=true} so the
 * caller can fall back to the PostgreSQL one-hop view in a later task.</p>
 */
@Service
public class TopologyService {

    public static final int MAX_DEPTH = 3;
    public static final int MAX_PATH_DEPTH = 10;

    private final GraphRepository graph;

    public TopologyService(GraphRepository graph) {
        this.graph = graph;
    }

    public TopologyView topology(TopologyQuery query) {
        Objects.requireNonNull(query, "query");
        requireId(query.rootId(), "root_id");
        if (query.depth() < 1 || query.depth() > MAX_DEPTH) {
            throw invalid("depth must be within [1, " + MAX_DEPTH + "]: " + query.depth());
        }
        if (query.limit() < 1 || query.limit() > TopologyQuery.MAX_LIMIT) {
            throw invalid("limit must be within [1, " + TopologyQuery.MAX_LIMIT + "]: "
                    + query.limit());
        }
        String direction = query.direction().toLowerCase(Locale.ROOT);
        if (!Set.of("in", "out", "both").contains(direction)) {
            throw invalid("direction must be one of in/out/both: " + query.direction());
        }
        TopologyQuery normalized = new TopologyQuery(query.rootId(), query.depth(), direction,
                query.relTypes(), query.limit());
        try {
            return graph.topology(normalized);
        } catch (GraphUnavailableException e) {
            return TopologyView.unavailable();
        }
    }

    public PathResult paths(UUID from, UUID to, int maxDepth) {
        requireId(from, "from");
        requireId(to, "to");
        if (maxDepth < 1 || maxDepth > MAX_PATH_DEPTH) {
            throw invalid("max_depth must be within [1, " + MAX_PATH_DEPTH + "]: " + maxDepth);
        }
        try {
            List<PathView> paths = graph.paths(from, to, maxDepth);
            return new PathResult(paths, false);
        } catch (GraphUnavailableException e) {
            return PathResult.unavailable();
        }
    }

    private static UUID requireId(UUID id, String field) {
        if (id == null) {
            throw invalid(field + " is required");
        }
        return id;
    }

    private static CmdbException invalid(String message) {
        return new CmdbException(ErrorCode.INVALID_REQUEST, message);
    }
}