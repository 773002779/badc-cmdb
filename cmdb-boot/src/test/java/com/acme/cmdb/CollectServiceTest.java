package com.acme.cmdb;

import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.discovery.app.CollectService;
import com.acme.cmdb.discovery.app.CollectStats;
import com.acme.cmdb.discovery.domain.CloudAccount;
import com.acme.cmdb.discovery.domain.CollectTask;
import com.acme.cmdb.discovery.infra.CloudAccountMapper;
import com.acme.cmdb.discovery.infra.CollectCursorMapper;
import com.acme.cmdb.discovery.infra.CollectResourceMapMapper;
import com.acme.cmdb.discovery.infra.CollectRunMapper;
import com.acme.cmdb.discovery.infra.CollectTaskMapper;
import com.acme.cmdb.discovery.spi.CloudConnector;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawResource;
import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 7 acceptance tests with an in-memory connector: writes CIs, advances the
 * cursor, retries a flaky connector and marks resources offline after three
 * consecutive misses.
 */
@SpringBootTest(properties = "cmdb.collect.scheduler.enabled=false")
@Import(CollectServiceTest.FakeConnectorConfig.class)
class CollectServiceTest extends PostgresTestBase {

    private static final String PROVIDER = "fake";
    private static final String ACCOUNT = "acct";
    private static final String REGION = "region-a";
    private static final String TYPE = "cloud_host";

    @Autowired
    private CollectService collectService;
    @Autowired
    private FakeConnector connector;
    @Autowired
    private CloudAccountMapper accountMapper;
    @Autowired
    private CollectTaskMapper taskMapper;
    @Autowired
    private CollectRunMapper runMapper;
    @Autowired
    private CollectCursorMapper cursorMapper;
    @Autowired
    private CollectResourceMapMapper resourceMapMapper;
    @Autowired
    private CiQueryService ciQueryService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private com.acme.cmdb.discovery.app.CredentialCipher cipher;

    private long accountId;
    private long taskId;

    @BeforeEach
    void setUp() {
        reset();
        connector.reset();
        accountId = accountMapper.insert(new CloudAccount(0, PROVIDER, ACCOUNT, "fake account",
                cipher.encrypt("{}"), null, List.of(REGION), "active", null, null));
        taskId = taskMapper.insert(new CollectTask(0, accountId, TYPE, "full", null, true,
                Map.of("env", "prod", "region", REGION), null, null, null));
    }

    @Test
    void runs_task_and_writes_cis() {
        connector.resources = List.of(resource("i-1", "host-1"), resource("i-2", "host-2"),
                resource("i-3", "host-3"));

        CollectStats stats = collectService.run(taskId);

        assertThat(stats.status()).isEqualTo("success");
        assertThat(stats.created()).isEqualTo(3);
        assertThat(countCis()).isEqualTo(3);
        assertThat(resourceMapMapper.countByScope(accountId, REGION, TYPE)).isEqualTo(3);
        assertThat(runMapper.findById(stats.runId()).orElseThrow().status()).isEqualTo("success");
    }

    @Test
    void advances_cursor_after_success() {
        connector.resources = List.of(resource("i-1", "host-1"));
        connector.nextCursor = "page-2";

        collectService.run(taskId);

        assertThat(connector.seenCursors).containsExactly((String) null);
        assertThat(cursorMapper.find(taskId, REGION, TYPE)).contains("page-2");

        connector.resources = List.of(resource("i-2", "host-2"));
        connector.nextCursor = null;
        collectService.run(taskId);

        assertThat(connector.seenCursors).containsExactly(null, "page-2");
    }

    @Test
    void retries_on_connector_error_until_success() {
        connector.resources = List.of(resource("i-1", "host-1"));
        connector.failuresRemaining = 2;

        CollectStats stats = collectService.run(taskId);

        assertThat(stats.status()).isEqualTo("success");
        assertThat(connector.listCalls.get()).isEqualTo(3);
        assertThat(countCis()).isEqualTo(1);
    }

    @Test
    void all_retries_failing_marks_run_failed_and_raises_5031() {
        connector.failuresRemaining = 3;

        assertThatThrownBy(() -> collectService.run(taskId))
                .hasMessageContaining("failed after 3 attempts")
                .extracting("code").isEqualTo("CMDB-5031");
        assertThat(jdbc.queryForObject("SELECT status FROM collect_run WHERE task_id = ?",
                String.class, taskId)).isEqualTo("failed");
    }

    @Test
    void marks_missing_after_three_rounds_and_sets_ci_offline() {
        connector.resources = List.of(resource("i-1", "host-1"), resource("i-2", "host-2"),
                resource("i-3", "host-3"));
        collectService.run(taskId);
        String goneKey = "fake:acct:region-a:cloud_host:i-1";
        java.util.UUID goneCi = ciIdOf(goneKey);

        connector.resources = List.of(resource("i-2", "host-2"), resource("i-3", "host-3"));
        collectService.run(taskId);
        collectService.run(taskId);
        CollectStats third = collectService.run(taskId);

        assertThat(third.missing()).isEqualTo(1);
        assertThat(ciQueryService.get(goneCi).status()).isEqualTo("offline");
        assertThat(resourceMapMapper.findByCi(goneCi).orElseThrow().state()).isEqualTo("missing");
    }

    private RawResource resource(String resourceId, String name) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("instance_id", resourceId);
        attrs.put("spec", "c6.large.2");
        attrs.put("status", "running");
        return RawResource.of(TYPE, resourceId, REGION, ACCOUNT, name, attrs,
                Map.of("system", "aaa"));
    }

    private int countCis() {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM ci WHERE unique_key LIKE 'fake:%'", Integer.class);
        return count == null ? 0 : count;
    }

    private java.util.UUID ciIdOf(String uniqueKey) {
        String id = jdbc.queryForObject("SELECT id FROM ci WHERE unique_key = ?",
                String.class, uniqueKey);
        return java.util.UUID.fromString(id);
    }

    private void reset() {
        String taskOfAccount = "SELECT id FROM collect_task WHERE account_id IN "
                + "(SELECT id FROM cloud_account WHERE provider = '" + PROVIDER + "')";
        jdbc.execute("DELETE FROM collect_run WHERE task_id IN (" + taskOfAccount + ")");
        jdbc.execute("DELETE FROM collect_cursor WHERE task_id IN (" + taskOfAccount + ")");
        jdbc.execute("DELETE FROM collect_resource_map WHERE account_id IN "
                + "(SELECT id FROM cloud_account WHERE provider = '" + PROVIDER + "')");
        jdbc.execute("DELETE FROM collect_task WHERE account_id IN "
                + "(SELECT id FROM cloud_account WHERE provider = '" + PROVIDER + "')");
        jdbc.execute("DELETE FROM cloud_account WHERE provider = '" + PROVIDER + "'");

        String ciOfFake = "SELECT id FROM ci WHERE unique_key LIKE 'fake:%'";
        jdbc.execute("DELETE FROM outbox_event WHERE aggregate_id IN "
                + "(SELECT id::text FROM ci WHERE unique_key LIKE 'fake:%')");
        jdbc.execute("DELETE FROM relation_history WHERE relation_id IN (SELECT id FROM relation "
                + "WHERE src_id IN (" + ciOfFake + ") OR dst_id IN (" + ciOfFake + "))");
        jdbc.execute("DELETE FROM relation WHERE src_id IN (" + ciOfFake + ") "
                + "OR dst_id IN (" + ciOfFake + ")");
        jdbc.execute("DELETE FROM reconcile_conflict WHERE ci_id IN (" + ciOfFake + ")");
        jdbc.execute("DELETE FROM ci_attr_version WHERE ci_id IN (" + ciOfFake + ")");
        jdbc.execute("DELETE FROM ci_history WHERE ci_id IN (" + ciOfFake + ")");
        jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (" + ciOfFake + ")");
        jdbc.execute("DELETE FROM ci_lock WHERE ci_id IN (" + ciOfFake + ")");
        jdbc.execute("DELETE FROM ci WHERE unique_key LIKE 'fake:%'");
    }

    @TestConfiguration
    static class FakeConnectorConfig {

        @Bean
        FakeConnector fakeConnector() {
            return new FakeConnector();
        }
    }

    static class FakeConnector implements CloudConnector {

        final AtomicInteger listCalls = new AtomicInteger();
        final List<String> seenCursors = new ArrayList<>();
        List<RawResource> resources = List.of();
        String nextCursor;
        int failuresRemaining;

        @Override
        public String provider() {
            return PROVIDER;
        }

        @Override
        public Stream<RawResource> list(CollectContext ctx) {
            listCalls.incrementAndGet();
            seenCursors.add(ctx.cursor());
            if (failuresRemaining > 0) {
                failuresRemaining--;
                throw new IllegalStateException("simulated connector failure");
            }
            if (nextCursor != null) {
                ctx.cursorSink().accept(nextCursor);
            }
            return resources.stream();
        }

        void reset() {
            listCalls.set(0);
            seenCursors.clear();
            resources = List.of();
            nextCursor = null;
            failuresRemaining = 0;
        }
    }
}