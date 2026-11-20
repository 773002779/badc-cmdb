package com.acme.cmdb.model;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.model.app.AttrDefCmd;
import com.acme.cmdb.model.app.CreateRelTypeCmd;
import com.acme.cmdb.model.app.CreateTypeCmd;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.AttrDef;
import com.acme.cmdb.model.domain.CiType;
import com.acme.cmdb.model.domain.RelType;
import com.acme.cmdb.model.infra.AttrDefMapper;
import com.acme.cmdb.model.infra.CiTypeMapper;
import com.acme.cmdb.model.infra.RelTypeMapper;
import com.acme.cmdb.test.EmbeddedPostgresExtension;
import org.assertj.core.api.ThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises the meta model against a real PostgreSQL 16 started by the shared
 * {@code cmdb-test-support} harness, with the V2 reference data already applied.
 */
@ExtendWith(EmbeddedPostgresExtension.class)
class ModelServiceTest {

    /** CI types created by these tests; they are removed before every test to stay order-independent. */
    private static final List<String> TEST_TYPE_CODES =
            List.of("host", "api_svc", "api_child");

    private static final List<String> TEST_REL_CODES = List.of("TEST_REL");

    private JdbcTemplate jdbc;
    private ModelService service;

    @BeforeEach
    void setUp(DataSource dataSource) {
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DELETE FROM ci_type WHERE code IN (" + quoted(TEST_TYPE_CODES) + ")");
        jdbc.execute("DELETE FROM rel_type WHERE code IN (" + quoted(TEST_REL_CODES) + ")");
        service = new ModelService(
                new CiTypeMapper(named), new AttrDefMapper(named), new RelTypeMapper(named));
    }

    // ------------------------------------------------------------------
    // The three acceptance tests from the task brief
    // ------------------------------------------------------------------

    @Test
    void rejects_duplicate_type_code() {
        service.createType(cmd("host"));

        assertThatThrownBy(() -> service.createType(cmd("host")))
                .isInstanceOf(CmdbException.class)
                .extracting("code")
                .isEqualTo("CMDB-4091");
    }

    @Test
    void inherits_attrs_from_parent() {
        // Seeded inheritance: k8s_pod.parent_id = k8s_workload.
        CiType pod = service.getType("k8s_pod");
        CiType workload = service.getType("k8s_workload");
        List<AttrDef> podAttrs = service.attrsOf(pod.id());

        assertThat(podAttrs).extracting(AttrDef::code)
                .contains("pod_uid", "phase", "node_name", "namespace", "kind", "replicas", "image");

        assertThat(podAttrs).filteredOn(attr -> attr.code().equals("namespace")).singleElement()
                .satisfies(attr -> assertThat(attr.ciTypeId()).isEqualTo(workload.id()));
        assertThat(podAttrs).filteredOn(attr -> attr.code().equals("pod_uid")).singleElement()
                .satisfies(attr -> assertThat(attr.ciTypeId()).isEqualTo(pod.id()));
    }

    @Test
    void rejects_missing_required_attr() {
        service.createType(cmd("host"));

        assertThatThrownBy(() -> service.validate("host", Map.of("name", "h1")))
                .isInstanceOf(CmdbException.class)
                .extracting("code")
                .isEqualTo("CMDB-4220");
    }

    // ------------------------------------------------------------------
    // Additional coverage
    // ------------------------------------------------------------------

    @Test
    void child_type_overrides_inherited_attribute() {
        service.createType(new CreateTypeCmd("api_child", "子类型", "k8s_workload", null, null,
                List.of(new AttrDefCmd("namespace", "命名空间", "string", false))));

        CiType child = service.getType("api_child");
        List<AttrDef> attrs = service.attrsOf(child.id());

        assertThat(attrs).filteredOn(attr -> attr.code().equals("namespace")).singleElement()
                .satisfies(attr -> {
                    assertThat(attr.ciTypeId()).isEqualTo(child.id());
                    assertThat(attr.required()).isFalse();
                });
        // Attributes that are only declared by the parent are still visible.
        assertThat(attrs).extracting(AttrDef::code).contains("kind", "replicas");
    }

    @Test
    void reports_every_invalid_field_at_once() {
        service.createType(new CreateTypeCmd("api_svc", "API 服务", null, null, null, List.of(
                new AttrDefCmd("service_code", "服务编码", "string", true, List.of(), null,
                        "^[A-Za-z][A-Za-z0-9_-]*$", false, "manual", false, 10, null),
                AttrDefCmd.enumOf("env", "环境", true, "prod", "staging"))));

        CmdbException exception = catchCmdbException(
                () -> service.validate("api_svc", Map.of("env", "dev", "service_code", "1bad")));

        assertThat(exception.code()).isEqualTo("CMDB-4220");
        assertThat(exception.getMessage()).contains("api_svc");
        assertThat(detailsFields(exception))
                .containsEntry("env", "must be one of prod, staging")
                .containsKey("service_code");
    }

    @Test
    void accepts_nested_enum_values_and_applies_seeded_regex() {
        List<AttrDef> attrs = service.attrsOf(service.getType("cloud_host").id());
        assertThat(attrs).filteredOn(attr -> attr.code().equals("status")).singleElement()
                .satisfies(attr -> assertThat(attr.enumValues())
                        .containsExactly("running", "stopped", "error"));

        // Valid seeded payload passes.
        service.validate("cloud_host", Map.of(
                "instance_id", "i-123", "private_ip", "10.0.0.1", "status", "running"));

        // Type, enum and regex violations are reported per field.
        CmdbException exception = catchCmdbException(
                () -> service.validate("cloud_host", Map.of(
                        "instance_id", "i-123", "private_ip", "10.0.0", "status", "bogus")));
        assertThat(detailsFields(exception))
                .containsEntry("status", "must be one of running, stopped, error")
                .containsEntry("private_ip", "does not match ^(\\d{1,3}\\.){3}\\d{1,3}$");
    }

    @Test
    void rejects_unknown_type() {
        assertThatThrownBy(() -> service.validate("does_not_exist", Map.of()))
                .isInstanceOf(CmdbException.class)
                .extracting("code")
                .isEqualTo("CMDB-4040");
    }

    @Test
    void creates_relation_type_and_rejects_duplicate_code() {
        RelType created = service.createRelType(new CreateRelTypeCmd("TEST_REL", "测试关系"));
        assertThat(created.code()).isEqualTo("TEST_REL");
        assertThat(created.direction()).isEqualTo("OUT");
        assertThat(created.cardinality()).isEqualTo("N:N");
        assertThat(created.impactEdge()).isTrue();
        assertThat(service.listRelTypes()).extracting(RelType::code).contains("TEST_REL");

        assertThatThrownBy(() -> service.createRelType(new CreateRelTypeCmd("TEST_REL", "测试关系")))
                .isInstanceOf(CmdbException.class)
                .extracting("code")
                .isEqualTo("CMDB-4091");
    }

    @Test
    void rejects_relation_type_with_unknown_ci_type() {
        assertThatThrownBy(() -> service.createRelType(
                new CreateRelTypeCmd("TEST_REL", "测试关系", "does_not_exist", null, null, null, null, null, null)))
                .isInstanceOf(CmdbException.class)
                .extracting("code")
                .isEqualTo("CMDB-4040");
    }

    @Test
    void seeds_reference_ci_and_relation_types() {
        assertThat(service.listTypes()).extracting(CiType::code)
                .contains("business_line", "cloud_host", "k8s_pod", "k8s_workload", "rds", "waf");
        assertThat(service.listRelTypes()).extracting(RelType::code)
                .contains("CONTAINS", "RUNS_ON", "DEPLOYS", "CONNECTS_TO", "DEPENDS_ON", "CALLS",
                        "MOUNTS", "PROTECTED_BY", "RESOLVES_TO", "BELONGS_TO", "SYNCED_FROM");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static CreateTypeCmd cmd(String code) {
        return new CreateTypeCmd(code, code + " 类型", null, null, null,
                List.of(AttrDefCmd.requiredString("instance_id", "实例 ID")));
    }

    private static CmdbException catchCmdbException(ThrowableAssert.ThrowingCallable action) {
        try {
            action.call();
        } catch (CmdbException e) {
            return e;
        } catch (Throwable t) {
            throw new AssertionError("expected CmdbException but got " + t, t);
        }
        throw new AssertionError("expected CmdbException but nothing was thrown");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> detailsFields(CmdbException exception) {
        assertThat(exception.details()).isInstanceOf(Map.class);
        Map<String, Object> details = (Map<String, Object>) exception.details();
        assertThat(details.get("fields")).isInstanceOf(Map.class);
        return (Map<String, String>) details.get("fields");
    }

    private static String quoted(List<String> values) {
        return values.stream().map(value -> "'" + value + "'").collect(Collectors.joining(","));
    }
}