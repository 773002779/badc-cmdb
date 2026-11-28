package com.acme.cmdb;

import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.CreateRelationCmd;
import com.acme.cmdb.core.app.RelationService;
import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end coverage of the M2-4 service catalogue: completeness, layered
 * blueprint, metadata edit through the CI write path and 404 semantics.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ServiceApiTest extends PostgresTestBase {

    private static final String PREFIX = "svctest:";
    private static final String SOURCE = "manual";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CiWriteService writeService;
    @Autowired
    private RelationService relationService;

    private UUID line;
    private UUID system;
    private UUID app;
    private UUID service;
    private UUID dependency;
    private UUID host;

    @BeforeEach
    void setUp() {
        reset();
        line = ci("business_line", "svctest:bl", "测试业务线",
                Map.of("owner", "架构组", "biz_level", "L2"));
        system = ci("system", "svctest:sys", "测试系统",
                Map.of("owner", "张工", "system_code", "svc-test-system"));
        app = ci("application", "svctest:app", "测试应用",
                Map.of("app_code", "svc-test-app", "owner", "李工"));
        service = ci("service", "svctest:svc", "测试服务",
                Map.of("service_code", "svc-test-service", "owner", "王工",
                        "sla_level", "99.95"));
        dependency = ci("service", "svctest:dep", "被依赖服务",
                Map.of("service_code", "svc-test-dep", "owner", "赵工",
                        "sla_level", "99.9"));
        host = ci("cloud_host", "svctest:host", "测试主机",
                Map.of("instance_id", "i-svctest-1"));

        relationService.create(CreateRelationCmd.of("CONTAINS", line, system, SOURCE));
        relationService.create(CreateRelationCmd.of("CONTAINS", system, app, SOURCE));
        relationService.create(CreateRelationCmd.of("CONTAINS", app, service, SOURCE));
        relationService.create(CreateRelationCmd.of("RUNS_ON", service, host, SOURCE));
        relationService.create(CreateRelationCmd.of("DEPENDS_ON", service, dependency, SOURCE));
        relationService.create(CreateRelationCmd.of("DEPENDS_ON", dependency, service, SOURCE));
    }

    @AfterEach
    void cleanUp() {
        reset();
    }

    @Test
    void catalogue_card_reports_full_completeness_and_blueprint_layers() {
        ResponseEntity<Map> list = rest.getForEntity(
                "/api/v1/services?page_size=50", Map.class);

        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<Map<String, Object>> items = (List<Map<String, Object>>) list.getBody().get("items");
        Map<String, Object> card = items.stream()
                .filter(item -> service.toString().equals(item.get("id")))
                .findFirst().orElseThrow();
        assertThat(card.get("name")).isEqualTo("测试服务");
        assertThat(card.get("code")).isEqualTo("svc-test-service");
        assertThat(card.get("completeness")).isEqualTo(100);
        assertThat((List<?>) card.get("gaps")).isEmpty();
        assertThat(card.get("system_name")).isEqualTo("测试系统");
        assertThat(card.get("resource_count")).isEqualTo(1);

        ResponseEntity<Map> blueprint = rest.getForEntity(
                "/api/v1/services/" + service + "/blueprint", Map.class);
        assertThat(blueprint.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = blueprint.getBody();
        assertThat((List<?>) body.get("lines")).hasSize(1);
        assertThat((List<?>) body.get("systems")).hasSize(1);
        assertThat((List<?>) body.get("applications")).hasSize(1);
        assertThat((List<Map<String, Object>>) body.get("resources"))
                .extracting(node -> node.get("type")).containsExactly("cloud_host");
        assertThat((List<Map<String, Object>>) body.get("dependencies"))
                .extracting(node -> node.get("id")).containsExactly(dependency.toString());
        assertThat((List<Map<String, Object>>) body.get("callers"))
                .extracting(node -> node.get("id")).containsExactly(dependency.toString());
    }

    @Test
    void incomplete_service_lists_gaps_and_update_raises_the_score() {
        UUID loose = ci("service", "svctest:loose", "未接入服务",
                Map.of("service_code", "svc-test-loose", "owner", "钱工"));

        ResponseEntity<Map> list = rest.getForEntity(
                "/api/v1/services?incomplete_only=true&page_size=50", Map.class);
        List<Map<String, Object>> items = (List<Map<String, Object>>) list.getBody().get("items");
        Map<String, Object> card = items.stream()
                .filter(item -> loose.toString().equals(item.get("id")))
                .findFirst().orElseThrow();
        List<String> gaps = ((List<Map<String, Object>>) card.get("gaps")).stream()
                .map(gap -> String.valueOf(gap.get("code"))).toList();
        assertThat(gaps).contains("sla_level", "system", "application", "runtime", "dependency");
        assertThat(card.get("completeness")).isEqualTo(45);

        ResponseEntity<Map> updated = rest.exchange("/api/v1/services/" + loose,
                HttpMethod.PUT, json(Map.of("attrs", Map.of("sla_level", "99.9"))), Map.class);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> cardAfter = (Map<String, Object>) updated.getBody().get("card");
        assertThat(cardAfter.get("completeness")).isEqualTo(55);
        List<String> gapsAfter = ((List<Map<String, Object>>) cardAfter.get("gaps")).stream()
                .map(gap -> String.valueOf(gap.get("code"))).toList();
        assertThat(gapsAfter).doesNotContain("sla_level");
        assertThat(updated.getBody().get("version")).isEqualTo(2);
    }

    @Test
    void unknown_or_non_service_ids_are_not_found() {
        assertThat(rest.getForEntity("/api/v1/services/" + UUID.randomUUID(), Map.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(rest.getForEntity("/api/v1/services/" + host, Map.class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ------------------------------------------------------------------

    private UUID ci(String type, String key, String name, Map<String, Object> attrs) {
        CiWriteResult result = writeService.write(new CiWriteCommand(SOURCE, type, key, name,
                new LinkedHashMap<>(attrs), Map.of(), SOURCE, List.of(), null, "in_use",
                "prod", null, null, null));
        return result.ciId();
    }

    private HttpEntity<Map<String, Object>> json(Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    private void reset() {
        String scope = "SELECT id FROM ci WHERE unique_key LIKE '" + PREFIX + "%'";
        jdbc.execute("DELETE FROM relation WHERE src_id IN (" + scope + ") OR dst_id IN ("
                + scope + ")");
        jdbc.execute("DELETE FROM outbox_event WHERE aggregate_id IN "
                + "(SELECT id::text FROM ci WHERE unique_key LIKE '" + PREFIX + "%')");
        jdbc.execute("DELETE FROM reconcile_conflict WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_attr_version WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_history WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_lock WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci WHERE unique_key LIKE '" + PREFIX + "%'");
    }
}
