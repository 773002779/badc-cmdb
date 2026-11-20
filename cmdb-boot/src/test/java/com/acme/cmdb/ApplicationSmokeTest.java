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