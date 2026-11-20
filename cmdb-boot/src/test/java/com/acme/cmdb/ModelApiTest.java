package com.acme.cmdb;

import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end coverage of the meta-model REST API, including the ApiError wire
 * shape produced by {@code GlobalExceptionHandler}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ModelApiTest extends PostgresTestBase {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void cleanUp() {
        jdbc.execute("DELETE FROM ci_type WHERE code IN ('api_host')");
        jdbc.execute("DELETE FROM rel_type WHERE code IN ('API_TEST_REL')");
    }

    @Test
    void creates_ci_type_and_returns_its_attributes() {
        ResponseEntity<Map> response = rest.postForEntity(
                "/api/v1/models/types", ciTypeBody("api_host"), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Map<String, Object> body = body(response);
        assertThat(body).containsEntry("code", "api_host").containsEntry("level", 1);
        assertThat(attributes(body)).singleElement()
                .satisfies(attr -> assertThat(attr)
                        .containsEntry("code", "instance_id")
                        .containsEntry("required", true)
                        .containsEntry("inherited", false)
                        .containsEntry("declaredByTypeCode", "api_host"));
    }

    @Test
    void lists_ci_types() {
        ResponseEntity<List> response = rest.getForEntity("/api/v1/models/types", List.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> types = ciTypes(response);
        assertThat(types).extracting(type -> type.get("code"))
                .contains("business_line", "cloud_host", "k8s_pod", "waf");
        // The collection view intentionally omits attribute payloads.
        assertThat(types).allSatisfy(
                type -> assertThat((List<?>) type.get("attrs")).isEmpty());
    }

    @Test
    void duplicate_type_code_returns_409() {
        rest.postForEntity("/api/v1/models/types", ciTypeBody("api_host"), Map.class);

        ResponseEntity<Map> duplicate = rest.postForEntity(
                "/api/v1/models/types", ciTypeBody("api_host"), Map.class);

        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(body(duplicate)).containsEntry("code", "CMDB-4091");
        assertThat(details(duplicate)).containsEntry("code", "api_host");
        assertThat(body(duplicate).get("requestId")).isNotNull();
    }

    @Test
    void invalid_type_definition_returns_400() {
        ResponseEntity<Map> response = rest.postForEntity("/api/v1/models/types",
                Map.of("code", "bad code!", "name", "坏类型"), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(response)).containsEntry("code", "CMDB-4001");
    }

    @Test
    void validate_reports_missing_required_attribute_as_422() {
        rest.postForEntity("/api/v1/models/types", ciTypeBody("api_host"), Map.class);

        ResponseEntity<Map> response = rest.postForEntity("/api/v1/models/validate",
                Map.of("typeCode", "api_host", "attrs", Map.of()), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(body(response)).containsEntry("code", "CMDB-4220");
        assertThat(fieldErrors(response)).containsEntry("instance_id", "is required");
    }

    @Test
    void validate_accepts_a_matching_payload() {
        rest.postForEntity("/api/v1/models/types", ciTypeBody("api_host"), Map.class);

        ResponseEntity<Map> response = rest.postForEntity("/api/v1/models/validate",
                Map.of("typeCode", "api_host", "attrs", Map.of("instance_id", "i-123")), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(body(response)).containsEntry("valid", true).containsEntry("typeCode", "api_host");
    }

    @Test
    void type_detail_includes_inherited_attributes() {
        ResponseEntity<Map> response = rest.getForEntity(
                "/api/v1/models/types/k8s_pod", Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> attrs = attributes(body(response));
        assertThat(attrs).extracting(attr -> attr.get("code"))
                .contains("pod_uid", "phase", "namespace", "kind", "replicas");

        Map<String, Object> namespace = only(attrs, "namespace");
        assertThat(namespace).containsEntry("inherited", true)
                .containsEntry("declaredByTypeCode", "k8s_workload");

        Map<String, Object> podUid = only(attrs, "pod_uid");
        assertThat(podUid).containsEntry("inherited", false)
                .containsEntry("declaredByTypeCode", "k8s_pod");
    }

    @Test
    void lists_the_seeded_relation_types() {
        ResponseEntity<List> response = rest.getForEntity("/api/v1/models/rel-types", List.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> relTypes = relTypes(response);
        assertThat(relTypes).extracting(relType -> relType.get("code"))
                .contains("CONTAINS", "RUNS_ON", "DEPLOYS", "CONNECTS_TO", "DEPENDS_ON", "CALLS",
                        "MOUNTS", "PROTECTED_BY", "RESOLVES_TO", "BELONGS_TO", "SYNCED_FROM");
        assertThat(only(relTypes, "CONNECTS_TO")).containsEntry("direction", "BOTH");
        assertThat(only(relTypes, "PROTECTED_BY")).containsEntry("impactEdge", false);
    }

    @Test
    void creates_relation_type_and_rejects_duplicate_code() {
        ResponseEntity<Map> created = rest.postForEntity("/api/v1/models/rel-types",
                Map.of("code", "API_TEST_REL", "name", "API 测试关系"), Map.class);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(body(created)).containsEntry("code", "API_TEST_REL")
                .containsEntry("direction", "OUT")
                .containsEntry("cardinality", "N:N");

        ResponseEntity<Map> duplicate = rest.postForEntity("/api/v1/models/rel-types",
                Map.of("code", "API_TEST_REL", "name", "API 测试关系"), Map.class);

        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(body(duplicate)).containsEntry("code", "CMDB-4091");
    }

    @Test
    void unknown_ci_type_returns_404() {
        ResponseEntity<Map> response = rest.getForEntity(
                "/api/v1/models/types/does_not_exist", Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body(response)).containsEntry("code", "CMDB-4040");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static Map<String, Object> ciTypeBody(String code) {
        return Map.of(
                "code", code,
                "name", "API 测试主机",
                "description", "created by ModelApiTest",
                "attrs", List.of(Map.of(
                        "code", "instance_id",
                        "name", "实例 ID",
                        "dataType", "string",
                        "required", true)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(ResponseEntity<Map> response) {
        Map<String, Object> body = response.getBody();
        assertThat(body).isNotNull();
        return body;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> details(ResponseEntity<Map> response) {
        Object details = body(response).get("details");
        assertThat(details).isInstanceOf(Map.class);
        return (Map<String, Object>) details;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> fieldErrors(ResponseEntity<Map> response) {
        Object fields = details(response).get("fields");
        assertThat(fields).isInstanceOf(Map.class);
        return (Map<String, String>) fields;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> attributes(Map<String, Object> body) {
        Object attrs = body.get("attrs");
        assertThat(attrs).isInstanceOf(List.class);
        return (List<Map<String, Object>>) attrs;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> relTypes(ResponseEntity<List> response) {
        List<Map<String, Object>> relTypes = (List<Map<String, Object>>) response.getBody();
        assertThat(relTypes).isNotNull();
        return relTypes;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> ciTypes(ResponseEntity<List> response) {
        List<Map<String, Object>> types = (List<Map<String, Object>>) response.getBody();
        assertThat(types).isNotNull();
        return types;
    }

    private static Map<String, Object> only(List<Map<String, Object>> items, String code) {
        return items.stream()
                .filter(item -> code.equals(item.get("code")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no element with code " + code));
    }
}