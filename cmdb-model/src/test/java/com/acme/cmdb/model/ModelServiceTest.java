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
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises the meta model against a real PostgreSQL 16 started by the shared
 * {@code cmdb-test-support} harness, with the V2 reference data already applied.
 *
 * <p>The service is wrapped in a programmatic transaction proxy (the test
 * constructs the service by hand rather than booting a Spring context), so the
 * rollback behaviour of {@code @Transactional} is exercised for real.</p>
 */
@ExtendWith(EmbeddedPostgresExtension.class)
class ModelServiceTest {

    /** CI types created by these tests; they are removed before every test to stay order-independent. */
    private static final List<String> TEST_TYPE_CODES =
            List.of("host", "api_svc", "api_child", "api_parent", "api_json", "api_datetime");

    private static final List<String> TEST_REL_CODES = List.of("TEST_REL");

    private DataSource dataSource;
    private NamedParameterJdbcTemplate named;
    private JdbcTemplate jdbc;
    private ModelService service;

    @BeforeEach
    void setUp(DataSource dataSource) {
        this.dataSource = dataSource;
        this.named = new NamedParameterJdbcTemplate(dataSource);
        this.jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DELETE FROM ci_type WHERE code IN (" + quoted(TEST_TYPE_CODES) + ")");
        jdbc.execute("DELETE FROM rel_type WHERE code IN (" + quoted(TEST_REL_CODES) + ")");
        service = transactional(new ModelService(
                new CiTypeMapper(named), new AttrDefMapper(named), new RelTypeMapper(named)));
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
    // Inheritance
    // ------------------------------------------------------------------

    @Test
    void child_type_overrides_inherited_attribute() {
        service.createType(new CreateTypeCmd("api_child", "子类型", "k8s_workload", null, null,
                List.of(new AttrDefCmd("replicas", "副本数", "int", false, List.of(), 2,
                        null, false, "manual", false, 10, null))));

        CiType child = service.getType("api_child");
        List<AttrDef> attrs = service.attrsOf(child.id());

        assertThat(attrs).filteredOn(attr -> attr.code().equals("replicas")).singleElement()
                .satisfies(attr -> {
                    assertThat(attr.ciTypeId()).isEqualTo(child.id());
                    assertThat(attr.defaultValue()).isEqualTo(2);
                });
        // Attributes that are only declared by the parent are still visible.
        assertThat(attrs).extracting(AttrDef::code).contains("kind", "image");
    }

    @Test
    void child_cannot_relax_required_parent_attribute() {
        service.createType(new CreateTypeCmd("api_parent", "父类型", null, null, null,
                List.of(AttrDefCmd.requiredString("region", "地域"))));

        CmdbException exception = catchCmdbException(() -> service.createType(
                new CreateTypeCmd("api_child", "子类型", "api_parent", null, null,
                        List.of(AttrDefCmd.optionalString("region", "地域")))));

        assertThat(exception.code()).isEqualTo("CMDB-4001");
        assertThat(exception.getMessage()).contains("region").contains("api_parent");
        assertThat(countCiType("api_child")).isZero();
    }

    @Test
    void child_validate_still_enforces_parent_required_attributes() {
        // k8s_pod inherits required namespace/kind from k8s_workload and adds required pod_uid.
        CmdbException exception = catchCmdbException(
                () -> service.validate("k8s_pod", Map.of("pod_uid", "uid-1")));

        assertThat(exception.code()).isEqualTo("CMDB-4220");
        assertThat(detailsFields(exception))
                .containsKeys("namespace", "kind")
                .doesNotContainKey("pod_uid");
    }

    // ------------------------------------------------------------------
    // Validation
    // ------------------------------------------------------------------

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
    void seeded_ipv4_and_cidr_validators_are_strict() {
        List<AttrDef> attrs = service.attrsOf(service.getType("cloud_host").id());
        assertThat(attrs).filteredOn(attr -> attr.code().equals("status")).singleElement()
                .satisfies(attr -> assertThat(attr.enumValues())
                        .containsExactly("running", "stopped", "error"));

        // Valid seeded payload passes, including a legal IPv4 address.
        service.validate("cloud_host", Map.of(
                "instance_id", "i-123", "private_ip", "10.20.30.40", "status", "running"));

        // Octets above 255 are rejected by the seeded IPv4 regex.
        CmdbException invalidIp = catchCmdbException(() -> service.validate("cloud_host", Map.of(
                "instance_id", "i-123", "private_ip", "999.0.0.1", "status", "bogus")));
        assertThat(detailsFields(invalidIp))
                .containsEntry("status", "must be one of running, stopped, error")
                .containsKey("private_ip");
        assertThat(detailsFields(invalidIp).get("private_ip")).startsWith("does not match");

        // CIDR suffixes above 32 are rejected as well.
        CmdbException invalidCidr = catchCmdbException(
                () -> service.validate("vpc", Map.of("vpc_id", "vpc-1", "cidr", "10.0.0.0/33")));
        assertThat(detailsFields(invalidCidr)).containsKey("cidr");
        service.validate("vpc", Map.of("vpc_id", "vpc-1", "cidr", "10.0.0.0/24"));
    }

    @Test
    void empty_json_object_is_a_valid_required_value() {
        service.createType(new CreateTypeCmd("api_json", "JSON 类型", null, null, null,
                List.of(new AttrDefCmd("config", "配置", "json", true))));

        // An empty object / array is a value, not a missing attribute.
        service.validate("api_json", Map.of("config", Map.of()));
        service.validate("api_json", Map.of("config", List.of()));

        CmdbException exception = catchCmdbException(() -> service.validate("api_json", Map.of()));
        assertThat(detailsFields(exception)).containsEntry("config", "is required");
    }

    @Test
    void datetime_accepts_only_canonical_shapes() {
        service.createType(new CreateTypeCmd("api_datetime", "时间类型", null, null, null,
                List.of(new AttrDefCmd("ts", "时间", "datetime", true))));

        // Review NB4: only shapes the write path can persist in canonical form.
        service.validate("api_datetime", Map.of("ts", Instant.parse("2026-10-19T13:20:00Z")));
        service.validate("api_datetime", Map.of("ts", OffsetDateTime.parse("2026-10-19T13:20:00+08:00")));
        service.validate("api_datetime", Map.of("ts", ZonedDateTime.parse("2026-10-19T13:20:00+08:00[Asia/Shanghai]")));
        service.validate("api_datetime", Map.of("ts", LocalDateTime.parse("2026-10-19T13:20:00")));
        service.validate("api_datetime", Map.of("ts", LocalDate.parse("2026-10-19")));
        service.validate("api_datetime", Map.of("ts", "2026-10-19T13:20:00Z"));

        CmdbException localTime = catchCmdbException(
                () -> service.validate("api_datetime", Map.of("ts", LocalTime.NOON)));
        assertThat(localTime.code()).isEqualTo("CMDB-4220");
        assertThat(detailsFields(localTime)).containsKey("ts");

        CmdbException badText = catchCmdbException(
                () -> service.validate("api_datetime", Map.of("ts", "not-a-datetime")));
        assertThat(detailsFields(badText)).containsEntry("ts", "expected an ISO-8601 datetime");
    }

    @Test
    void rejects_unknown_type() {
        assertThatThrownBy(() -> service.validate("does_not_exist", Map.of()))
                .isInstanceOf(CmdbException.class)
                .extracting("code")
                .isEqualTo("CMDB-4040");
    }

    // ------------------------------------------------------------------
    // Relation types
    // ------------------------------------------------------------------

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
    void rejects_relation_type_weight_with_more_than_two_decimals() {
        CmdbException exception = catchCmdbException(() -> service.createRelType(
                new CreateRelTypeCmd("TEST_REL", "测试关系", null, null, null, null, true,
                        new BigDecimal("1.234"), null)));
        assertThat(exception.code()).isEqualTo("CMDB-4001");
        assertThat(exception.getMessage()).contains("weight");
        assertThat(countRelType("TEST_REL")).isZero();

        RelType created = service.createRelType(new CreateRelTypeCmd("TEST_REL", "测试关系",
                null, null, null, null, true, new BigDecimal("1.25"), null));
        assertThat(created.weight()).isEqualByComparingTo("1.25");
    }

    // ------------------------------------------------------------------
    // Definition limits and atomicity
    // ------------------------------------------------------------------

    @Test
    void rejects_over_long_definition_fields_before_insert() {
        List<CreateTypeCmd> invalidCommands = List.of(
                new CreateTypeCmd("host", "n".repeat(129)),
                new CreateTypeCmd("h".repeat(65), "类型"),
                withAttribute(new AttrDefCmd("instance_id", "n".repeat(129), "string", true)),
                withAttribute(new AttrDefCmd("c".repeat(65), "实例 ID", "string", true)),
                withAttribute(new AttrDefCmd("instance_id", "实例 ID", "string", true, List.of(),
                        null, "v".repeat(513), false, "manual", false, 0, null)));

        for (CreateTypeCmd invalid : invalidCommands) {
            CmdbException exception = catchCmdbException(() -> service.createType(invalid));
            assertThat(exception.code()).as("command code %s", invalid.code()).isEqualTo("CMDB-4001");
            assertThat(exception.getMessage()).contains("at most");
            assertThat(countCiType(invalid.code())).isZero();
        }

        CmdbException relException = catchCmdbException(
                () -> service.createRelType(new CreateRelTypeCmd("R".repeat(65), "关系")));
        assertThat(relException.code()).isEqualTo("CMDB-4001");
        assertThat(relException.getMessage()).contains("at most");
    }

    @Test
    void rolls_back_partial_type_when_attribute_insert_fails() {
        AttrDefMapper failingMapper = new AttrDefMapper(named) {
            @Override
            public void insert(AttrDef attr) {
                super.insert(attr);
                throw new IllegalStateException("simulated failure after attribute insert");
            }
        };
        ModelService failingService = transactional(new ModelService(
                new CiTypeMapper(named), failingMapper, new RelTypeMapper(named)));

        assertThatThrownBy(() -> failingService.createType(cmd("host")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(countCiType("host")).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from attr_def a join ci_type t on t.id = a.ci_type_id
                 where t.code = 'host'
                """, Integer.class)).isZero();
    }

    // ------------------------------------------------------------------
    // Seed data
    // ------------------------------------------------------------------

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

    /**
     * Wraps the service in a real Spring transaction proxy so {@code @Transactional}
     * is honoured exactly as in the application context.
     */
    private ModelService transactional(ModelService target) {
        ProxyFactory proxyFactory = new ProxyFactory(target);
        proxyFactory.setProxyTargetClass(true);
        proxyFactory.addAdvice(new TransactionInterceptor(
                new DataSourceTransactionManager(dataSource),
                new AnnotationTransactionAttributeSource()));
        return (ModelService) proxyFactory.getProxy();
    }

    private static CreateTypeCmd cmd(String code) {
        return new CreateTypeCmd(code, code + " 类型", null, null, null,
                List.of(AttrDefCmd.requiredString("instance_id", "实例 ID")));
    }

    private static CreateTypeCmd withAttribute(AttrDefCmd attr) {
        return new CreateTypeCmd("host", "host 类型", null, null, null, List.of(attr));
    }

    private int countCiType(String code) {
        Integer count = jdbc.queryForObject("select count(*) from ci_type where code = ?",
                Integer.class, code);
        return count == null ? 0 : count;
    }

    private int countRelType(String code) {
        Integer count = jdbc.queryForObject("select count(*) from rel_type where code = ?",
                Integer.class, code);
        return count == null ? 0 : count;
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