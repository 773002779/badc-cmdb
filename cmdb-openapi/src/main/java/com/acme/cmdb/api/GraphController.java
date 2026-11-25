package com.acme.cmdb.api;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.infra.OutboxMapper;
import com.acme.cmdb.graph.GraphProjector;
import com.acme.cmdb.graph.GraphUnavailableException;
import com.acme.cmdb.security.RequiresPermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Graph projection operations.
 *
 * <p>{@code POST /rebuild} is the recovery path when the outbox poller parked
 * events or the graph was restored from a backup: it clears Neo4j and replays
 * every live CI and relation from PostgreSQL. {@code GET /status} exposes the
 * degraded flag and the pending outbox depth so operators can see whether the
 * projection is keeping up.</p>
 */
@RestController
@RequestMapping("/api/v1/graph")
public class GraphController {

    private final GraphProjector projector;
    private final OutboxMapper outboxMapper;

    public GraphController(GraphProjector projector, OutboxMapper outboxMapper) {
        this.projector = projector;
        this.outboxMapper = outboxMapper;
    }

    @GetMapping("/status")
    @RequiresPermission("ci:read")
    public Map<String, Object> status() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("degraded", projector.isDegraded());
        body.put("pending_events", outboxMapper.countPending());
        return body;
    }

    @PostMapping("/rebuild")
    @RequiresPermission("graph:admin")
    public GraphProjector.RebuildResult rebuild() {
        try {
            return projector.rebuildAll();
        } catch (GraphUnavailableException e) {
            throw new CmdbException(ErrorCode.GRAPH_UNAVAILABLE,
                    "Graph rebuild failed: Neo4j is unavailable");
        }
    }
}
