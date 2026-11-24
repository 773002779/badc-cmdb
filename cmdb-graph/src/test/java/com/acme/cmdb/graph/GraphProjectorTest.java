package com.acme.cmdb.graph;

import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.domain.Relation;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Session;
import org.neo4j.harness.Neo4j;
import org.neo4j.harness.Neo4jBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Projection tests against an in-process Neo4j (no Docker in this environment,
 * per the SDD environment ruling: {@code neo4j-harness} instead of
 * Testcontainers).
 */
class GraphProjectorTest {

    private static Neo4j neo4j;
    private static Driver driver;

    private Neo4jGraphRepository repository;
    private GraphProjector projector;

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
        projector = new GraphProjector(repository, consumer -> {
        }, () -> List.of(), id -> "RUNS_ON");
    }

    @Test
    void relation_event_projects_typed_edge_and_expiry_deletes_it() {
        UUID src = UUID.randomUUID();
        UUID dst = UUID.randomUUID();
        UUID relationId = UUID.randomUUID();
        mergeNode(src, "app-1", 1);
        mergeNode(dst, "host-1", 1);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("relationId", relationId.toString());
        payload.put("type", "RUNS_ON");
        payload.put("srcId", src.toString());
        payload.put("dstId", dst.toString());
        payload.put("source", "agent");
        payload.put("confidence", 0.99);
        payload.put("props", Map.of("port", 8080));

        assertThat(projector.project(OutboxEvent.relationEvent(relationId,
                OutboxEvent.EVENT_RELATION_CREATED, payload, Instant.now()))).isTrue();
        assertThat(repository.countEdges()).isEqualTo(1);
        assertThat(edgeCount("RUNS_ON")).isEqualTo(1);

        assertThat(projector.project(OutboxEvent.relationEvent(relationId,
                OutboxEvent.EVENT_RELATION_EXPIRED, payload, Instant.now()))).isTrue();
        assertThat(repository.countEdges()).isZero();
    }

    @Test
    void older_event_does_not_overwrite_newer_node_state() {
        UUID id = UUID.randomUUID();

        projector.project(ciEvent(id, "new-name", 3));
        projector.project(ciEvent(id, "old-name", 2));

        assertThat(nodeName(id)).isEqualTo("new-name");
        assertThat(nodeVersion(id)).isEqualTo(3);
    }

    @Test
    void rebuild_reproduces_pg_counts() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<CiSummary> summaries = List.of(
                summary(a, "host-a", 1), summary(b, "host-b", 2));
        Relation relation = new Relation(UUID.randomUUID(), "default", 1L, a, b, "manual",
                BigDecimal.ONE, Map.of("port", 3306), Instant.now(), null, "tester", Instant.now());
        GraphProjector rebuild = new GraphProjector(repository,
                consumer -> summaries.forEach(consumer),
                () -> List.of(relation),
                id -> "CONNECTS_TO");

        GraphProjector.RebuildResult first = rebuild.rebuildAll();
        assertThat(first.nodes()).isEqualTo(2);
        assertThat(first.edges()).isEqualTo(1);
        assertThat(repository.countNodes()).isEqualTo(2);
        assertThat(repository.countEdges()).isEqualTo(1);

        GraphProjector.RebuildResult second = rebuild.rebuildAll();
        assertThat(second).isEqualTo(first);
        assertThat(repository.countNodes()).isEqualTo(2);
        assertThat(repository.countEdges()).isEqualTo(1);
    }

    @Test
    void unrelated_events_are_ignored() {
        OutboxEvent event = new OutboxEvent(null, UUID.randomUUID(), "default", "ci",
                UUID.randomUUID().toString(), "ci.something", Map.of(), null, 0, Instant.now(),
                null);

        assertThat(projector.project(event)).isFalse();
    }

    private void mergeNode(UUID id, String name, long version) {
        repository.mergeCi(new GraphNode(id, "cloud_host", name, "in_use", "prod",
                Instant.now(), version));
    }

    private static OutboxEvent ciEvent(UUID id, String name, long version) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ciId", id.toString());
        payload.put("version", version);
        payload.put("type", "cloud_host");
        payload.put("name", name);
        payload.put("status", "in_use");
        payload.put("env", "prod");
        payload.put("updatedAt", Instant.now().toString());
        payload.put("changes", List.of());
        return OutboxEvent.ciEvent(id, OutboxEvent.EVENT_CI_UPDATED, payload, Instant.now());
    }

    private static CiSummary summary(UUID id, String name, long version) {
        return new CiSummary(id, 1L, "cloud_host", name, "in_use", "prod", null, null,
                Map.of(), Map.of(), null, BigDecimal.ONE, "manual", version, Instant.now());
    }

    private int edgeCount(String type) {
        try (Session session = driver.session()) {
            return session.executeRead(tx -> tx.run(
                    "MATCH ()-[r:" + type + "]->() RETURN count(r) AS c")
                    .single().get("c").asInt());
        }
    }

    private String nodeName(UUID id) {
        try (Session session = driver.session()) {
            return session.executeRead(tx -> tx.run(
                            "MATCH (n:CI {id: $id}) RETURN n.name AS name",
                            Map.of("id", id.toString()))
                    .single().get("name").asString());
        }
    }

    private long nodeVersion(UUID id) {
        try (Session session = driver.session()) {
            return session.executeRead(tx -> tx.run(
                            "MATCH (n:CI {id: $id}) RETURN n.version AS version",
                            Map.of("id", id.toString()))
                    .single().get("version").asLong());
        }
    }
}