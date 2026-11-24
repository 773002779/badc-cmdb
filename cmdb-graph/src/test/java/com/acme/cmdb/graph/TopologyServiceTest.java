package com.acme.cmdb.graph;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.harness.Neo4j;
import org.neo4j.harness.Neo4jBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Topology/path behaviour including limit truncation and degradation. */
class TopologyServiceTest {

    private static Neo4j neo4j;
    private static Driver driver;

    private Neo4jGraphRepository repository;
    private TopologyService service;

    private UUID a;
    private UUID b;
    private UUID c;

    @BeforeAll
    static void startNeo4j() {
        neo4j = Neo4jBuilders.newInProcessBuilder().withDisabledServer().build();
        driver = GraphDatabase.driver(neo4j.boltURI(), AuthTokens.none());
    }

    @AfterAll
    static void stopNeo4j() {
        if (driver != null) {
            driver.close();
        }
        if (neo4j != null) {
            neo4j.close();
        }
    }

    @BeforeEach
    void setUp() {
        repository = new Neo4jGraphRepository(driver);
        repository.clear();
        service = new TopologyService(repository);
        a = UUID.randomUUID();
        b = UUID.randomUUID();
        c = UUID.randomUUID();
        mergeNode(a, "a");
        mergeNode(b, "b");
        mergeNode(c, "c");
        mergeEdge(a, b, "RUNS_ON");
        mergeEdge(b, c, "CONNECTS_TO");
    }

    @Test
    void returns_two_hop_neighbours_with_edges() {
        TopologyView view = service.topology(
                new TopologyQuery(a, 2, "out", Set.of(), 500));

        assertThat(view.degraded()).isFalse();
        assertThat(view.nodes()).extracting(GraphNode::id)
                .containsExactlyInAnyOrder(a, b, c);
        assertThat(view.edges()).hasSize(2);
    }

    @Test
    void respects_depth_and_relationship_filter() {
        assertThat(service.topology(new TopologyQuery(a, 1, "out", Set.of(), 500)).nodes())
                .extracting(GraphNode::id).containsExactlyInAnyOrder(a, b);

        TopologyView filtered = service.topology(
                new TopologyQuery(a, 2, "out", Set.of("CONNECTS_TO"), 500));
        assertThat(filtered.edges()).isEmpty();
        assertThat(filtered.nodes()).extracting(GraphNode::id).containsExactly(a);
    }

    @Test
    void both_direction_preserves_stored_edge_orientation() {
        repository.mergeRelation(new GraphEdge(UUID.randomUUID(), "DEPENDS_ON", c, a, "manual",
                BigDecimal.ONE, Map.of(), Instant.now()));

        TopologyView view = service.topology(new TopologyQuery(b, 2, "both", Set.of(), 500));

        GraphEdge edge = view.edges().stream()
                .filter(candidate -> "DEPENDS_ON".equals(candidate.type()))
                .findFirst().orElseThrow();
        assertThat(edge.srcId()).isEqualTo(c);
        assertThat(edge.dstId()).isEqualTo(a);
    }

    @Test
    void truncates_when_over_limit() {
        TopologyView view = service.topology(new TopologyQuery(a, 2, "both", Set.of(), 2));

        assertThat(view.truncated()).isTrue();
        assertThat(view.nodes()).hasSize(2);
        assertThat(view.edges()).allSatisfy(edge -> {
            assertThat(view.nodes()).extracting(GraphNode::id)
                    .contains(edge.srcId(), edge.dstId());
        });
    }

    @Test
    void finds_paths_between_two_cis() {
        PathResult result = service.paths(a, c, 2);

        assertThat(result.degraded()).isFalse();
        assertThat(result.paths()).singleElement().satisfies(path -> {
            assertThat(path.nodeIds()).containsExactly(a, b, c);
            assertThat(path.edgeTypes()).containsExactly("RUNS_ON", "CONNECTS_TO");
        });
    }

    @Test
    void degrades_instead_of_failing_when_graph_is_down() {
        GraphRepository down = mock(GraphRepository.class);
        when(down.topology(any())).thenThrow(new GraphUnavailableException("down", null));
        when(down.paths(any(), any(), any(Integer.class)))
                .thenThrow(new GraphUnavailableException("down", null));
        TopologyService degraded = new TopologyService(down);

        assertThat(degraded.topology(TopologyQuery.of(a)).degraded()).isTrue();
        assertThat(degraded.paths(a, b, 2).degraded()).isTrue();
        assertThat(degraded.paths(a, b, 2).paths()).isEmpty();
    }

    private void mergeNode(UUID id, String name) {
        repository.mergeCi(new GraphNode(id, "cloud_host", name, "in_use", "prod",
                Instant.now(), 1));
    }

    private void mergeEdge(UUID src, UUID dst, String type) {
        repository.mergeRelation(new GraphEdge(UUID.randomUUID(), type, src, dst, "manual",
                BigDecimal.ONE, Map.of(), Instant.now()));
    }
}