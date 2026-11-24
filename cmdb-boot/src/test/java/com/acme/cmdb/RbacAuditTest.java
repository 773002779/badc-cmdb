package com.acme.cmdb;

import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.model.app.AttrDefCmd;
import com.acme.cmdb.model.app.CreateTypeCmd;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.security.LoginService;
import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 10 acceptance: authentication, read-only RBAC, field masking by role,
 * hash-chained audit and the Ansible inventory.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "cmdb.security.enabled=true",
                "cmdb.security.token-secret=rbac-audit-test-secret-0123456789abcdef",
                "cmdb.security.max-failed-logins=99"
        })
class RbacAuditTest extends PostgresTestBase {

    private static final String TYPE = "rbac_host";
    private static final String PREFIX = "rbac:";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ModelService modelService;
    @Autowired
    private CiWriteService writeService;
    @Autowired
    private LoginService loginService;

    @BeforeEach
    void setUp() {
        // JDK HttpURLConnection refuses to read a 401 response while streaming a
        // POST body; buffering the body lets the test assert the error payload.
        if (rest.getRestTemplate().getRequestFactory()
                instanceof SimpleClientHttpRequestFactory factory) {
            factory.setOutputStreaming(false);
        }
        reset();
        ensureType();
    }

    @Test
    void unauthenticated_request_is_401() {
        ResponseEntity<Map> response = rest.getForEntity("/api/v1/cis", Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).containsEntry("code", "CMDB-4010");
    }

    @Test
    void read_only_user_cannot_write_ci() {
        String token = login("viewer", "viewer123");

        ResponseEntity<Map> response = rest.exchange("/api/v1/cis", HttpMethod.POST,
                json(token, Map.of("type", TYPE, "name", "forbidden", "attrs", Map.of())),
                Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).containsEntry("code", "CMDB-4030");
    }

    @Test
    void admin_create_and_update_write_hash_chained_audit() {
        String token = login("admin", "admin123");

        ResponseEntity<Map> created = rest.exchange("/api/v1/cis", HttpMethod.POST,
                json(token, Map.of(
                        "type", TYPE,
                        "unique_key", PREFIX + "audited",
                        "name", "audited-host",
                        "attrs", Map.of("instance_id", "i-audit", "secret", "top-secret"),
                        "tags", Map.of("service", "order-svc", "env", "prod"))),
                Map.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<Map> updated = rest.exchange("/api/v1/cis/" + created.getBody().get("id"),
                HttpMethod.PUT, json(token, Map.of(
                        "name", "audited-host-2",
                        "attrs", Map.of("instance_id", "i-audit"),
                        "expected_version", created.getBody().get("version"))),
                Map.class);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody()).containsEntry("name", "audited-host-2");

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT action, object_id, hash_prev, hash_self FROM audit_log ORDER BY id");
        assertThat(rows).extracting(row -> row.get("action"))
                .contains("auth.login", "ci.create", "ci.update");
        assertThat(rows.get(0).get("hash_prev")).isNull();
        for (int i = 1; i < rows.size(); i++) {
            assertThat(rows.get(i).get("hash_prev"))
                    .as("hash link at row " + i)
                    .isEqualTo(rows.get(i - 1).get("hash_self"));
        }

        ResponseEntity<Map> verify = rest.exchange("/api/v1/audit/verify?limit=200",
                HttpMethod.GET, new HttpEntity<>(headers(token)), Map.class);
        assertThat(verify.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(verify.getBody()).containsEntry("valid", true);
    }

    @Test
    void sensitive_attribute_is_masked_for_viewer_and_visible_to_admin() {
        writeService.write(new CiWriteCommand("manual", TYPE, PREFIX + "secret", "secret-host",
                Map.of("instance_id", "i-secret", "secret", "classified"),
                Map.of("service", "order-svc"), "tester", List.of(), null, null, null, null,
                null, null));

        String viewer = login("viewer", "viewer123");
        ResponseEntity<Map> viewerView = rest.exchange(
                "/api/v1/cis?type=" + TYPE + "&tag=service:order-svc", HttpMethod.GET,
                new HttpEntity<>(headers(viewer)), Map.class);
        Map<String, Object> item = firstItem(viewerView);
        @SuppressWarnings("unchecked")
        Map<String, Object> viewerAttrs = (Map<String, Object>) item.get("attrs");
        @SuppressWarnings("unchecked")
        List<String> viewerMasked = (List<String>) item.get("masked");
        assertThat(viewerAttrs).doesNotContainKey("secret");
        assertThat(viewerMasked).contains("secret");

        String admin = login("admin", "admin123");
        ResponseEntity<Map> adminView = rest.exchange(
                "/api/v1/cis?type=" + TYPE + "&tag=service:order-svc", HttpMethod.GET,
                new HttpEntity<>(headers(admin)), Map.class);
        Map<String, Object> adminItem = firstItem(adminView);
        @SuppressWarnings("unchecked")
        Map<String, Object> adminAttrs = (Map<String, Object>) adminItem.get("attrs");
        @SuppressWarnings("unchecked")
        List<String> adminMasked = (List<String>) adminItem.get("masked");
        assertThat(adminAttrs).containsEntry("secret", "classified");
        assertThat(adminMasked).isEmpty();
    }

    @Test
    void inventory_groups_by_service_and_excludes_sensitive_attrs() {
        host("10.20.30.40", "service", "order-svc");
        host("10.20.30.41", "system", "aaa-ticket");

        String token = login("viewer", "viewer123");
        ResponseEntity<Map> response = rest.exchange(
                "/api/v1/inventory/ansible?group_by=service&include=hostvars", HttpMethod.GET,
                new HttpEntity<>(headers(token)), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = body(response);
        assertThat(body).containsKeys("order-svc", "aaa-ticket", "_meta");
        assertThat(groupHosts(body, "order-svc")).containsExactly("10.20.30.40");
        Map<String, Object> hostvars = (Map<String, Object>) body.get("_meta");
        Map<String, Object> vars = (Map<String, Object>) ((Map<String, Object>)
                hostvars.get("hostvars")).get("10.20.30.40");
        assertThat(vars).containsEntry("name", "host-10.20.30.40")
                .containsEntry("tag_service", "order-svc")
                .doesNotContainKey("secret");
    }

    @Test
    void audit_endpoint_requires_permission() {
        String token = login("viewer", "viewer123");

        ResponseEntity<Map> response = rest.exchange("/api/v1/audit/logs", HttpMethod.GET,
                new HttpEntity<>(headers(token)), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void bad_credentials_are_rejected_and_logged() {
        // LoginService is invoked directly: the JDK HttpURLConnection used by
        // TestRestTemplate cannot read a 401 body while streaming a POST body.
        assertThatThrownBy(() -> loginService.login("admin", "wrong"))
                .isInstanceOf(CmdbException.class)
                .hasMessageContaining("用户名或密码错误");

        Integer failures = jdbc.queryForObject(
                "SELECT count(*) FROM login_log WHERE username = 'admin' AND result = 'fail'",
                Integer.class);
        assertThat(failures).isEqualTo(1);
    }

    // ------------------------------------------------------------------

    private String login(String username, String password) {
        ResponseEntity<Map> response = rest.postForEntity("/api/v1/auth/login",
                Map.of("username", username, "password", password), Map.class);
        assertThat(response.getStatusCode()).as("login " + username).isEqualTo(HttpStatus.OK);
        return (String) body(response).get("token");
    }

    private void host(String ip, String tagKey, String tagValue) {
        writeService.write(new CiWriteCommand("manual", "cloud_host", PREFIX + ip,
                "host-" + ip, Map.of("instance_id", ip, "private_ip", ip),
                Map.of(tagKey, tagValue, "env", "prod"), "tester", List.of(), null, null, "prod",
                null, null, null));
    }

    private void ensureType() {
        boolean exists = modelService.listTypes().stream()
                .anyMatch(type -> type.code().equals(TYPE));
        if (exists) {
            return;
        }
        modelService.createType(new CreateTypeCmd(TYPE, "RBAC 测试主机", null, null, null,
                List.of(
                        new AttrDefCmd("instance_id", "实例 ID", "string", true, List.of(), null,
                                null, false, "manual", true, 10, null),
                        new AttrDefCmd("private_ip", "私网 IP", "string", false, List.of(), null,
                                null, false, "manual", true, 20, null),
                        new AttrDefCmd("secret", "敏感字段", "string", false, List.of(), null,
                                null, true, "manual", false, 30, null))));
    }

    private void reset() {
        jdbc.execute("DELETE FROM audit_log");
        jdbc.execute("DELETE FROM login_log");
        String ciOfType = "SELECT id FROM ci WHERE unique_key LIKE '" + PREFIX + "%'";
        jdbc.execute("DELETE FROM outbox_event WHERE aggregate_id IN (SELECT id::text FROM ci "
                + "WHERE unique_key LIKE '" + PREFIX + "%')");
        jdbc.execute("DELETE FROM ci_attr_version WHERE ci_id IN (" + ciOfType + ")");
        jdbc.execute("DELETE FROM ci_history WHERE ci_id IN (" + ciOfType + ")");
        jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (" + ciOfType + ")");
        jdbc.execute("DELETE FROM ci_lock WHERE ci_id IN (" + ciOfType + ")");
        jdbc.execute("DELETE FROM ci WHERE unique_key LIKE '" + PREFIX + "%'");
    }

    private HttpEntity<Map<String, Object>> json(String token, Map<String, Object> body) {
        HttpHeaders headers = headers(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    private HttpHeaders headers(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(ResponseEntity<Map> response) {
        return (Map<String, Object>) response.getBody();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstItem(ResponseEntity<Map> response) {
        List<Map<String, Object>> items = (List<Map<String, Object>>) body(response).get("items");
        assertThat(items).isNotEmpty();
        return items.get(0);
    }

    @SuppressWarnings("unchecked")
    private static List<String> groupHosts(Map<String, Object> body, String group) {
        Map<String, Object> entry = (Map<String, Object>) body.get(group);
        return (List<String>) entry.get("hosts");
    }
}