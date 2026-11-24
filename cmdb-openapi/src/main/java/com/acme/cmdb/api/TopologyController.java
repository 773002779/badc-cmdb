package com.acme.cmdb.api;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.graph.PathResult;
import com.acme.cmdb.graph.TopologyQuery;
import com.acme.cmdb.graph.TopologyService;
import com.acme.cmdb.graph.TopologyView;
import com.acme.cmdb.security.RequiresPermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Topology and path queries (API design 1.5). A graph outage returns HTTP 200
 * with {@code degraded=true}, never 500.
 */
@RestController
@RequestMapping("/api/v1/topology")
@RequiresPermission("ci:read")
public class TopologyController {

    private final TopologyService topologyService;

    public TopologyController(TopologyService topologyService) {
        this.topologyService = topologyService;
    }

    @GetMapping
    public TopologyView topology(
            @RequestParam(name = "root_type", defaultValue = "ci") String rootType,
            @RequestParam(name = "root_id") String rootId,
            @RequestParam(name = "depth", defaultValue = "2") int depth,
            @RequestParam(name = "direction", defaultValue = "both") String direction,
            @RequestParam(name = "types", required = false) List<String> types,
            @RequestParam(name = "limit", defaultValue = "500") int limit) {
        if (!"ci".equalsIgnoreCase(rootType)) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "root_type must be 'ci' in M1: " + rootType);
        }
        Set<String> relTypes = types == null ? Set.of() : new LinkedHashSet<>(types);
        return topologyService.topology(new TopologyQuery(parseId(rootId, "root_id"), depth,
                direction, relTypes, limit));
    }

    @GetMapping("/paths")
    public PathResult paths(
            @RequestParam(name = "from") String from,
            @RequestParam(name = "to") String to,
            @RequestParam(name = "max_depth", defaultValue = "3") int maxDepth) {
        return topologyService.paths(parseId(from, "from"), parseId(to, "to"), maxDepth);
    }

    private static UUID parseId(String raw, String field) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "Invalid " + field + ": " + raw);
        }
    }
}