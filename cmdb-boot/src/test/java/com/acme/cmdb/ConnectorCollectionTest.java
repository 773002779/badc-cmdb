package com.acme.cmdb;

import com.acme.cmdb.discovery.app.CollectService;
import com.acme.cmdb.discovery.app.CollectStats;
import com.acme.cmdb.discovery.connector.huawei.HuaweiConnector;
import com.acme.cmdb.discovery.connector.huawei.HuaweiFixtureApi;
import com.acme.cmdb.discovery.connector.k8s.K8sConnector;
import com.acme.cmdb.discovery.connector.k8s.K8sFixtureApi;
import com.acme.cmdb.discovery.domain.CloudAccount;
import com.acme.cmdb.discovery.domain.CollectTask;
import com.acme.cmdb.discovery.infra.CloudAccountMapper;
import com.acme.cmdb.discovery.infra.CollectTaskMapper;
import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end fixture collection: provider normalization + the real CI write
 * path. A rerun must not create CIs or bump versions; the K8s run must produce
 * the ownerRef/selector relation set.
 */
@SpringBootTest(properties = "cmdb.collect.scheduler.enabled=false")
@Import(ConnectorCollectionTest.ConnectorConfig.class)
class ConnectorCollectionTest extends PostgresTestBase {

    @Autowired
    private CollectService collectService;
    @Autowired
    private CloudAccountMapper accountMapper;
    @Autowired
    private CollectTaskMapper taskMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private com.acme.cmdb.discovery.app.CredentialCipher cipher;

    @BeforeEach
    void setUp() {
        reset();
    }

    @Test
    void huawei_fixture_writes_nine_cis_and_rerun_is_idempotent() {
        long accountId = account("huawei", "123456", "cn-north-4");
        long taskId = task(accountId, "huawei-all", "cn-north-4");

        CollectStats first = collectService.run(taskId);
        CollectStats second = collectService.run(taskId);

        assertThat(first.created()).isEqualTo(9);
        assertThat(first.failed()).isZero();
        assertThat(second.created()).isZero();
        assertThat(second.updated()).isZero();
        assertThat(second.unchanged()).isEqualTo(9);
        assertThat(count("SELECT count(*) FROM ci WHERE unique_key LIKE 'huawei:%'"))
                .isEqualTo(9);
        assertThat(count("SELECT max(version) FROM ci WHERE unique_key LIKE 'huawei:%'"))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM relation WHERE src_id IN "
                + "(SELECT id FROM ci WHERE unique_key LIKE 'huawei:%')"))
                .isEqualTo(1); // EIP -> ECS CONNECTS_TO
    }

    @Test
    void k8s_fixture_writes_seven_cis_and_six_relations() {
        long accountId = account("k8s", "cluster-uid-1", "cluster-uid-1");
        long taskId = task(accountId, "k8s-all", "cluster-uid-1");

        CollectStats stats = collectService.run(taskId);

        assertThat(stats.created()).isEqualTo(7);
        assertThat(stats.failed()).isZero();
        assertThat(count("SELECT count(*) FROM ci WHERE unique_key LIKE 'k8s:%'"))
                .isEqualTo(7);
        assertThat(count("SELECT count(*) FROM relation WHERE src_id IN "
                + "(SELECT id FROM ci WHERE unique_key LIKE 'k8s:%')"))
                .isEqualTo(6);
        // The terminated pod outside the retention window never reaches PG.
        assertThat(count("SELECT count(*) FROM ci WHERE unique_key LIKE 'k8s:%pod-uid-old'"))
                .isZero();
    }

    private long account(String provider, String accountId, String region) {
        return accountMapper.insert(new CloudAccount(0, provider, accountId, provider,
                cipher.encrypt("{}"), null, List.of(region), "active", null, null));
    }

    private long task(long accountId, String resourceType, String region) {
        return taskMapper.insert(new CollectTask(0, accountId, resourceType, "full", null, true,
                java.util.Map.of("region", region, "env", "prod"), null, null, null));
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private void reset() {
        for (String provider : List.of("huawei", "k8s")) {
            String taskOfAccount = "SELECT id FROM collect_task WHERE account_id IN "
                    + "(SELECT id FROM cloud_account WHERE provider = '" + provider + "')";
            jdbc.execute("DELETE FROM collect_run WHERE task_id IN (" + taskOfAccount + ")");
            jdbc.execute("DELETE FROM collect_cursor WHERE task_id IN (" + taskOfAccount + ")");
            jdbc.execute("DELETE FROM collect_resource_map WHERE account_id IN "
                    + "(SELECT id FROM cloud_account WHERE provider = '" + provider + "')");
            jdbc.execute("DELETE FROM collect_task WHERE account_id IN "
                    + "(SELECT id FROM cloud_account WHERE provider = '" + provider + "')");
            jdbc.execute("DELETE FROM cloud_account WHERE provider = '" + provider + "'");

            String ciOfProvider = "SELECT id FROM ci WHERE unique_key LIKE '" + provider + ":%'";
            jdbc.execute("DELETE FROM outbox_event WHERE aggregate_id IN "
                    + "(SELECT id::text FROM ci WHERE unique_key LIKE '" + provider + ":%')");
            jdbc.execute("DELETE FROM relation_history WHERE relation_id IN "
                    + "(SELECT id FROM relation WHERE src_id IN (" + ciOfProvider + ") "
                    + "OR dst_id IN (" + ciOfProvider + "))");
            jdbc.execute("DELETE FROM relation WHERE src_id IN (" + ciOfProvider + ") "
                    + "OR dst_id IN (" + ciOfProvider + ")");
            jdbc.execute("DELETE FROM reconcile_conflict WHERE ci_id IN (" + ciOfProvider + ")");
            jdbc.execute("DELETE FROM ci_attr_version WHERE ci_id IN (" + ciOfProvider + ")");
            jdbc.execute("DELETE FROM ci_history WHERE ci_id IN (" + ciOfProvider + ")");
            jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (" + ciOfProvider + ")");
            jdbc.execute("DELETE FROM ci_lock WHERE ci_id IN (" + ciOfProvider + ")");
            jdbc.execute("DELETE FROM ci WHERE unique_key LIKE '" + provider + ":%'");
        }
    }

    @TestConfiguration
    static class ConnectorConfig {

        @Bean
        HuaweiConnector huaweiConnector() {
            return new HuaweiConnector(new HuaweiFixtureApi());
        }

        @Bean
        K8sConnector k8sConnector() {
            return new K8sConnector(new K8sFixtureApi());
        }
    }
}