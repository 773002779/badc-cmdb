package com.acme.cmdb.graph;

import java.util.List;
import java.util.UUID;

/**
 * Graph projection and query port. The production implementation is Neo4j; the
 * interface keeps the projector and topology service testable without a graph
 * server.
 *
 * <p>Query methods throw {@link GraphUnavailableException} when the store cannot
 * be reached; callers must degrade according to the M1 review focus instead of
 * returning HTTP 500.</p>
 */
public interface GraphRepository {

    void mergeCi(GraphNode node);

    /** Soft-deletes a node; edges are removed separately by the caller. */
    void deleteCi(UUID id);

    void mergeRelation(GraphEdge edge);

    void deleteRelation(UUID relationId);

    /** Removes every node and edge; only the rebuild path may call this. */
    void clear();

    boolean isDegraded();

    TopologyView topology(TopologyQuery query);

    List<PathView> paths(UUID from, UUID to, int maxDepth);

    int countNodes();

    int countEdges();
}