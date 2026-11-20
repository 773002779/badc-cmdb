package com.acme.cmdb;

import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationSmokeTest extends PostgresTestBase {

    private static final int CONFIGURED_SERVER_PORT = 8080;

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void actuator_health_is_up() {
        ResponseEntity<String> response = rest.getForEntity("/actuator/health", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void flyway_migration_v1_is_applied() {
        Integer appliedV1 = jdbc.queryForObject(
                "select count(*) from flyway_schema_history where version = '1' and success = true",
                Integer.class);

        assertThat(appliedV1).isEqualTo(1);
    }

    @Test
    void flyway_migration_v2_is_applied_with_reference_data() {
        Integer appliedV2 = jdbc.queryForObject(
                "select count(*) from flyway_schema_history where version = '2' and success = true",
                Integer.class);
        assertThat(appliedV2).isEqualTo(1);

        // 30 CI types and 11 relation types required by the design doc (8.2/8.3).
        Integer ciTypes = jdbc.queryForObject("""
                select count(*) from ci_type where code in (
                  'business_line','system','module','application','service','environment',
                  'cloud_host','bare_metal','k8s_cluster','k8s_node','k8s_workload','k8s_pod','function',
                  'vpc','subnet','load_balancer','eip','nat','security_group','dns',
                  'cloud_disk','object_storage','file_storage',
                  'rds','redis','mongodb',
                  'message_queue','api_gateway','certificate','waf')
                """, Integer.class);
        assertThat(ciTypes).isEqualTo(30);

        Integer relTypes = jdbc.queryForObject("""
                select count(*) from rel_type where code in (
                  'CONTAINS','RUNS_ON','DEPLOYS','CONNECTS_TO','DEPENDS_ON','CALLS',
                  'MOUNTS','PROTECTED_BY','RESOLVES_TO','BELONGS_TO','SYNCED_FROM')
                """, Integer.class);
        assertThat(relTypes).isEqualTo(11);

        Integer podInheritance = jdbc.queryForObject("""
                select count(*) from ci_type child
                  join ci_type parent on parent.id = child.parent_id
                 where child.code = 'k8s_pod' and parent.code = 'k8s_workload'
                """, Integer.class);
        assertThat(podInheritance).isEqualTo(1);

        Integer modelVersion = jdbc.queryForObject(
                "select count(*) from model_version where version = 1 and status = 'published'",
                Integer.class);
        assertThat(modelVersion).isEqualTo(1);
    }

    @Test
    void flyway_migration_v3_is_applied_with_ci_tables() {
        Integer appliedV3 = jdbc.queryForObject(
                "select count(*) from flyway_schema_history where version = '3' and success = true",
                Integer.class);
        assertThat(appliedV3).isEqualTo(1);

        List<String> tables = jdbc.queryForList(
                "select table_name from information_schema.tables where table_schema = 'public'",
                String.class);
        assertThat(tables).contains(
                "ci", "ci_attr_version", "ci_tag", "ci_history", "ci_lock",
                "reconcile_conflict", "outbox_event");
    }

    @Test
    void required_postgres_extensions_are_installed() {
        List<String> extensions = jdbc.queryForList("select extname from pg_extension", String.class);

        assertThat(extensions).contains("pgcrypto", "pg_trgm");
    }

    @Test
    void runs_on_postgresql_16() {
        assertThat(jdbc.queryForObject("select version()", String.class)).contains("PostgreSQL 16");
    }

    @Test
    void server_port_is_not_the_configured_default() {
        assertThat(port).isNotEqualTo(CONFIGURED_SERVER_PORT);
    }
}