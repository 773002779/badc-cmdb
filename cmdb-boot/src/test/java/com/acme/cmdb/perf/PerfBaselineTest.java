package com.acme.cmdb.perf;

import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.graph.Neo4jGraphRepository;
import com.acme.cmdb.graph.TopologyQuery;
import com.acme.cmdb.graph.TopologyService;
import com.acme.cmdb.graph.TopologyView;
import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Session;
import org.neo4j.harness.Neo4j;
import org.neo4j.harness.Neo4jBuilders;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * M1 performance baseline (Task 11). Excluded from the default build
 * ({@code <excludedGroups>perf</excludedGroups>}); run with:
 *
 * <pre>
 * mvn -pl cmdb-boot -am -Dgroups=perf -DexcludedGroups= -Dtest=PerfBaselineTest test
 * </pre>
 *
 * <p>Scale is configurable so a laptop can run a reduced smoke variant:
 * {@code -Dperf.ciCount=10000 -Dperf.topologySamples=10}. Defaults match the
 * acceptance target: 100k CIs, 1M relations, P95 point query &lt;= 200 ms and
 * P95 three-hop topology &lt;= 2 s.</p>
 */
@Tag("perf")
@SpringBootTest(properties = "cmdb.collect.scheduler.enabled=false")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(value = 30, unit = TimeUnit.MINUTES)
class PerfBaselineTest extends PostgresTestBase {

    private static final String PREFIX = "perf:";

    private final int ciCount = Integer.getInteger("perf.ciCount", 100_000);
    private final int samples = Integer.getInteger("perf.samples", 1_000);
    private final int topologySamples = Integer.getInteger("perf.topologySamples", 50);
    private final boolean graphEnabled = !"false".equals(System.getProperty("perf.graph"));

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CiQueryService ciQueryService;

    private List<UUID> ids;
    private Neo4j neo4j;
    private Driver driver;

    @BeforeAll
    void seed() {
        cleanup();
        seedCi();
        ids = jdbc.queryForList("SELECT id FROM ci WHERE unique_key LIKE 'perf:%' "
                + "ORDER BY random() LIMIT ?", UUID.class, samples);
        assertThat(ids).hasSize(samples);
        if (graphEnabled) {
            seedGraph();
        }
    }

    @AfterAll
    void tearDown() {
        if (driver != null) {
            driver.close();
        }
        if (neo4j != null) {
            neo4j.close();
        }
        cleanup();
    }

    @Test
    void point_query_p95_under_200ms() {
        ciQueryService.get(ids.get(0)); // JIT/connection warm-up
        long[] nanos = new long[samples];
        for (int i = 0; i < samples; i++) {
            long start = System.nanoTime();
            assertThat(ciQueryService.get(ids.get(i)).id()).isEqualTo(ids.get(i));
            nanos[i] = System.nanoTime() - start;
        }
        long p95 = percentileMillis(nanos, 0.95);
        System.out.println("PERF point_query ci=" + ciCount + " samples=" + samples
                + " p50=" + percentileMillis(nanos, 0.50) + "ms p95=" + p95 + "ms");
        assertThat(p95).as("P95 point query").isLessThanOrEqualTo(200L);
    }

    @Test
    void three_hop_topology_p95_under_2s() {
        if (!graphEnabled) {
            return;
        }
        TopologyService topology = new TopologyService(new Neo4jGraphRepository(driver));
        topology.topology(new TopologyQuery(ids.get(0), 3, "both", java.util.Set.of(), 500));
        long[] nanos = new long[topologySamples];
        for (int i = 0; i < topologySamples; i++) {
            UUID root = ids.get(i);
            long start = System.nanoTime();
            TopologyView view = topology.topology(new TopologyQuery(root, 3, "both",
                    java.util.Set.of(), 500));
            nanos[i] = System.nanoTime() - start;
            assertThat(view.degraded()).isFalse();
            assertThat(view.nodes()).isNotEmpty();
        }
        long p95 = percentileMillis(nanos, 0.95);
        System.out.println("PERF topology depth=3 graphNodes=" + ciCount
                + " graphEdges=" + (long) ciCount * 10 + " samples=" + topologySamples
                + " p50=" + percentileMillis(nanos, 0.50) + "ms p95=" + p95 + "ms");
        assertThat(p95).as("P95 three-hop topology").isLessThanOrEqualTo(2_000L);
    }

    // ------------------------------------------------------------------

    private void seedCi() {
        jdbc.update("""
                INSERT INTO ci (id, tenant_id, type_id, name, unique_key, status, env, owner_id,
                                org_unit_id, quality_score, confidence, source, attrs, version,
                                created_at, updated_at, created_by, updated_by)
                SELECT gen_random_uuid(), 'default', t.id,
                       'perf-host-' || lpad(i::text, 6, '0'),
                       'perf:host:' || i, 'in_use',
                       CASE WHEN i % 5 = 0 THEN 'test' ELSE 'prod' END,
                       (i % 500) + 1, (i % 20) + 1, 60 + (i % 40), 1.00, 'cloud_api',
                       jsonb_build_object(
                         'instance_id', 'i-' || lpad(i::text, 7, '0'),
                         'spec', 'c6.' || (2 + i % 8) || 'xlarge.' || (1 + i % 4),
                         'image', 'img-centos-79',
                         'status', 'running',
                         'private_ip', '10.' || (i / 65536) % 256 || '.'
                                       || (i / 256) % 256 || '.' || i % 256,
                         'zone', 'cn-north-4' || chr(97 + i % 3)),
                       1, now() - ((i % 30) || ' days')::interval,
                       now() - ((i % 720) || ' minutes')::interval, 'seed', 'seed'
                  FROM generate_series(1, """ + ciCount + """
                ) AS i
                  CROSS JOIN (SELECT id FROM ci_type WHERE code = 'cloud_host') AS t
                """);
        jdbc.update("""
                INSERT INTO relation (id, tenant_id, type_id, src_id, dst_id, source, confidence,
                                      props, valid_from, valid_to, created_by, created_at)
                SELECT gen_random_uuid(), 'default', rt.id, src.id, dst.id, 'cloud_api', 0.99,
                       '{}'::jsonb, now(), NULL, 'seed', now()
                  FROM generate_series(1, """ + ciCount + """
                ) AS i
                  CROSS JOIN generate_series(1, 10) AS k
                  JOIN ci src ON src.unique_key = 'perf:host:' || i
                  JOIN ci dst ON dst.unique_key = 'perf:host:'
                                 || (((i * 7 + k - 1) % """ + ciCount + """
                ) + 1)
                  CROSS JOIN (SELECT id FROM rel_type WHERE code = 'CONNECTS_TO') AS rt
                """);
        jdbc.execute("ANALYZE ci");
        jdbc.execute("ANALYZE relation");
    }

    private void seedGraph() {
        neo4j = Neo4jBuilders.newInProcessBuilder().withDisabledServer().build();
        driver = GraphDatabase.driver(neo4j.boltURI(), AuthTokens.none());
        try (Session session = driver.session()) {
            session.run("CREATE INDEX ci_id IF NOT EXISTS FOR (n:CI) ON (n.id)").consume();
            List<Map<String, Object>> batch = new ArrayList<>(5_000);
            jdbc.query("SELECT id, name, status, env, version FROM ci "
                    + "WHERE unique_key LIKE 'perf:%' ORDER BY unique_key", rs -> {
                batch.add(Map.of("id", rs.getObject("id", UUID.class).toString(),
                        "name", rs.getString("name"),
                        "type", "cloud_host",
                        "status", rs.getString("status"),
                        "env", rs.getString("env") == null ? "prod" : rs.getString("env"),
                        "version", rs.getLong("version"),
                        "updatedAt", "2026-10-19T00:00:00Z"));
                if (batch.size() == 5_000) {
                    mergeNodes(session, batch);
                    batch.clear();
                }
            });
            if (!batch.isEmpty()) {
                mergeNodes(session, batch);
                batch.clear();
            }

            jdbc.query("SELECT id, src_id, dst_id FROM relation WHERE src_id IN "
                    + "(SELECT id FROM ci WHERE unique_key LIKE 'perf:%')", rs -> {
                batch.add(Map.of("src", rs.getObject("src_id", UUID.class).toString(),
                        "dst", rs.getObject("dst_id", UUID.class).toString(),
                        "rid", rs.getObject("id", UUID.class).toString()));
                if (batch.size() == 5_000) {
                    mergeEdges(session, batch);
                    batch.clear();
                }
            });
            if (!batch.isEmpty()) {
                mergeEdges(session, batch);
            }
        }
    }

    private static void mergeNodes(Session session, List<Map<String, Object>> rows) {
        session.executeWrite(tx -> {
            tx.run("""
                    UNWIND $rows AS r
                    MERGE (n:CI {id: r.id})
                    SET n.name = r.name, n.type = r.type, n.status = r.status, n.env = r.env,
                        n.updated_at = r.updatedAt, n.version = r.version
                    """, Map.of("rows", List.copyOf(rows))).consume();
            return null;
        });
    }

    private static void mergeEdges(Session session, List<Map<String, Object>> rows) {
        session.executeWrite(tx -> {
            tx.run("""
                    UNWIND $rows AS r
                    MATCH (a:CI {id: r.src}), (b:CI {id: r.dst})
                    CREATE (a)-[:CONNECTS_TO {relationId: r.rid, source: 'perf',
                                              confidence: 0.99, props_json: '{}',
                                              valid_from: '2026-10-19T00:00:00Z'}]->(b)
                    """, Map.of("rows", List.copyOf(rows))).consume();
            return null;
        });
    }

    /** Mirrors the seed SQL: gen_random_uuid() is not reproducible, so the graph
     *  test needs a stable id derivation for the same rows. */
    private static UUID idOf(int i) {
        return UUID.nameUUIDFromBytes(("perf-host-" + i).getBytes(
                java.nio.charset.StandardCharsets.UTF_8));
    }

    private void cleanup() {
        jdbc.execute("DELETE FROM relation WHERE src_id IN (SELECT id FROM ci "
                + "WHERE unique_key LIKE 'perf:%') OR dst_id IN (SELECT id FROM ci "
                + "WHERE unique_key LIKE 'perf:%')");
        jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (SELECT id FROM ci "
                + "WHERE unique_key LIKE 'perf:%')");
        jdbc.execute("DELETE FROM ci WHERE unique_key LIKE 'perf:%'");
    }

    private static long percentileMillis(long[] nanos, double percentile) {
        long[] copy = nanos.clone();
        java.util.Arrays.sort(copy);
        int index = Math.max(0, (int) Math.ceil(percentile * copy.length) - 1);
        return copy[index] / 1_000_000;
    }
}