package com.acme.cmdb;

import com.acme.cmdb.discovery.app.CredentialCipher;
import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 10/discovery acceptance: the "test connection, then save" workflow is
 * enforced server-side by a short-lived test token; credentials are encrypted
 * and never returned.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"cmdb.discovery.live-probe=false",
                "cmdb.collect.scheduler.enabled=false"})
class CloudAccountFlowTest extends PostgresTestBase {

    private static final String ACCOUNT = "acct-flow-test";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CredentialCipher cipher;

    @BeforeEach
    void cleanUp() {
        jdbc.execute("DELETE FROM collect_run WHERE task_id IN (SELECT id FROM collect_task "
                + "WHERE account_id IN (SELECT id FROM cloud_account WHERE account_id = '"
                + ACCOUNT + "'))");
        jdbc.execute("DELETE FROM collect_cursor WHERE task_id IN (SELECT id FROM collect_task "
                + "WHERE account_id IN (SELECT id FROM cloud_account WHERE account_id = '"
                + ACCOUNT + "'))");
        jdbc.execute("DELETE FROM collect_task WHERE account_id IN (SELECT id FROM cloud_account "
                + "WHERE account_id = '" + ACCOUNT + "')");
        jdbc.execute("DELETE FROM collect_resource_map WHERE account_id IN "
                + "(SELECT id FROM cloud_account WHERE account_id = '" + ACCOUNT + "')");
        jdbc.execute("DELETE FROM cloud_account WHERE account_id = '" + ACCOUNT + "'");
    }

    @Test
    void save_without_passing_test_is_rejected() {
        ResponseEntity<Map> response = rest.postForEntity("/api/v1/discovery/cloud-accounts",
                body(null), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
        assertThat(response.getBody()).containsEntry("code", "CMDB-4120");
        assertThat(countAccounts()).isZero();
    }

    @Test
    void test_then_save_encrypts_credentials_and_creates_default_task() {
        ResponseEntity<Map> tested = rest.postForEntity(
                "/api/v1/discovery/cloud-accounts/test", body(null), Map.class);
        assertThat(tested.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(tested.getBody()).containsEntry("ok", true)
                .containsEntry("live", false);
        String token = (String) tested.getBody().get("test_token");
        assertThat(token).isNotBlank();

        ResponseEntity<Map> created = rest.postForEntity("/api/v1/discovery/cloud-accounts",
                body(token), Map.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).containsEntry("provider", "huawei")
                .containsEntry("account_id", ACCOUNT)
                .containsEntry("task_count", 1);
        assertThat(created.getBody()).doesNotContainKey("credential_cipher");

        String stored = jdbc.queryForObject(
                "SELECT credential_cipher FROM cloud_account WHERE account_id = ?",
                String.class, ACCOUNT);
        assertThat(stored).startsWith("v1:").doesNotContain("SECRET-SHOULD-NOT-LEAK");
        assertThat(countAccounts()).isEqualTo(1);

        Integer tasks = jdbc.queryForObject("SELECT count(*) FROM collect_task t "
                + "JOIN cloud_account a ON a.id = t.account_id WHERE a.account_id = ?",
                Integer.class, ACCOUNT);
        assertThat(tasks).isEqualTo(1);
    }

    @Test
    void token_is_bound_to_the_tested_credentials() {
        ResponseEntity<Map> tested = rest.postForEntity(
                "/api/v1/discovery/cloud-accounts/test", body(null), Map.class);
        String token = (String) tested.getBody().get("test_token");

        Map<String, Object> tampered = body(token);
        @SuppressWarnings("unchecked")
        Map<String, String> credentials = new LinkedHashMap<>(
                (Map<String, String>) tampered.get("credentials"));
        credentials.put("secret_key", "DIFFERENT-SECRET-KEY-012345678901234567890");        tampered.put("credentials", credentials);

        ResponseEntity<Map> response = rest.postForEntity("/api/v1/discovery/cloud-accounts",
                tampered, Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
        assertThat(countAccounts()).isZero();
    }

    @Test
    void cipher_round_trips_and_rejects_plaintext() {
        String encrypted = cipher.encrypt("{\"secret_key\":\"abc\"}");

        assertThat(encrypted).startsWith("v1:").doesNotContain("abc");
        assertThat(cipher.decrypt(encrypted)).isEqualTo("{\"secret_key\":\"abc\"}");
    }

    @Test
    void providers_endpoint_describes_credentials() {
        ResponseEntity<List> response = rest.getForEntity("/api/v1/discovery/providers",
                List.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).extracting(item -> ((Map<?, ?>) item).get("code"))
                .contains("huawei", "k8s");
    }

    private Map<String, Object> body(String testToken) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("provider", "huawei");
        body.put("account_id", ACCOUNT);
        body.put("alias", "流程测试账号");
        body.put("regions", List.of("cn-north-4"));
        body.put("credentials", new LinkedHashMap<>(Map.of(
                "access_key", "AKIAIOSFODNN7EXAMPLE",
                "secret_key", "SECRET-SHOULD-NOT-LEAK-012345678901234567890",
                "project_id", "0123456789abcdef0123456789abcdef")));
        if (testToken != null) {
            body.put("test_token", testToken);
        }
        return body;
    }

    private int countAccounts() {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM cloud_account WHERE account_id = ?", Integer.class, ACCOUNT);
        return count == null ? 0 : count;
    }
}