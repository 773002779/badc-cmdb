package com.acme.cmdb;

import com.acme.cmdb.common.governance.DiscrepancySink;
import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.ReconcileConflict;
import com.acme.cmdb.core.infra.ReconcileConflictMapper;
import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Governance loop (M2-3): a major quality issue creates a task, the task is
 * assigned/fixed/reviewed/closed, the review resolves the issue, and a manual
 * conflict arbitration writes the chosen candidate through the CI write path.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GovernanceApiTest extends PostgresTestBase {

    private static final String PREFIX = "gtest:";
    private static final String SOURCE = "manual";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CiWriteService writeService;
    @Autowired
    private ReconcileConflictMapper conflictMapper;
    @Autowired
    private DiscrepancySink discrepancySink;

    @BeforeEach
    void setUp() {
        reset();
    }

    @AfterEach
    void cleanUp() {
        reset();
    }

    @Test
    void quality_run_creates_a_task_and_the_full_loop_closes_the_issue() {
        UUID service = ci("service", "gtest:svc", "gtest-service",
                Map.of("service_code", "gtest-service", "owner", "测试负责人",
                        "sla_level", "99.9"));
        runQuality(service);

        Map<String, Object> task = onlyTask(service);
        assertThat(task.get("priority")).isEqualTo("P1");   // major -> P1
        assertThat(task.get("status")).isEqualTo("open");
        assertThat(task.get("issue_id")).isNotNull();
        assertThat(task.get("overdue")).isEqualTo(false);
        String taskId = String.valueOf(task.get("id"));

        Map<String, Object> assigned = post("/api/v1/governance/tasks/" + taskId + "/assign",
                Map.of("assignee", "zhang.ops", "comment", "请处理"));
        assertThat(assigned.get("status")).isEqualTo("assigned");
        assertThat(assigned.get("assignee")).isEqualTo("zhang.ops");

        Map<String, Object> fixed = post("/api/v1/governance/tasks/" + taskId + "/fix",
                Map.of("comment", "已补充运行主机"));
        assertThat(fixed.get("status")).isEqualTo("fixed");

        Map<String, Object> verified = post("/api/v1/governance/tasks/" + taskId + "/verify",
                Map.of("passed", true, "comment", "复核通过"));
        assertThat(verified.get("status")).isEqualTo("verified");

        Map<String, Object> closed = post("/api/v1/governance/tasks/" + taskId + "/close",
                Map.of("comment", "归档"));
        assertThat(closed.get("status")).isEqualTo("closed");
        assertThat(closed.get("closed_at")).isNotNull();

        ResponseEntity<Map> detail = rest.getForEntity(
                "/api/v1/governance/tasks/" + taskId, Map.class);
        assertThat(((List<?>) detail.getBody().get("events"))).hasSize(5);

        ResponseEntity<Map> issues = rest.getForEntity("/api/v1/quality/issues?status=resolved"
                + "&ci_id=" + service, Map.class);
        assertThat(((List<Map<String, Object>>) issues.getBody().get("items")))
                .anySatisfy(issue -> assertThat(issue.get("rule_code"))
                        .isEqualTo("service_runtime_required"));

        ResponseEntity<Map> metrics = rest.getForEntity("/api/v1/governance/metrics", Map.class);
        assertThat(((Number) metrics.getBody().get("closed_last_week")).intValue())
                .isGreaterThanOrEqualTo(1);
        assertThat(((Map<?, ?>) metrics.getBody().get("by_status")).get("closed"))
                .isNotNull();
    }

    @Test
    void converting_a_warn_issue_creates_one_task_and_is_idempotent() {
        UUID host = ci("cloud_host", "gtest:host", "gtest-host",
                Map.of("instance_id", "i-gtest-1"));
        jdbc.update("UPDATE ci SET updated_at = now() - interval '30 days' "
                + "WHERE id = CAST(? AS uuid)", host.toString());
        runQuality(host);

        ResponseEntity<Map> issues = rest.getForEntity("/api/v1/quality/issues?status=open"
                + "&ci_id=" + host, Map.class);
        Map<String, Object> stale = ((List<Map<String, Object>>) issues.getBody().get("items"))
                .stream().filter(issue -> "host_stale".equals(issue.get("rule_code")))
                .findFirst().orElseThrow();
        assertThat(onlyTask(host)).as("warn issues do not auto-create tasks").isNull();

        String issueId = String.valueOf(stale.get("id"));
        Map<String, Object> created = post("/api/v1/governance/tasks",
                Map.of("issue_id", issueId));
        assertThat(created.get("priority")).isEqualTo("P2");
        assertThat(created.get("title")).asString().contains("云主机超过 7 天未更新");

        Map<String, Object> again = post("/api/v1/governance/tasks",
                Map.of("issue_id", issueId));
        assertThat(again.get("id")).isEqualTo(created.get("id"));

        ResponseEntity<Map> tasks = rest.getForEntity(
                "/api/v1/governance/tasks?ci_id=" + host, Map.class);
        assertThat(((Number) tasks.getBody().get("total")).intValue()).isEqualTo(1);
    }

    @Test
    void conflict_resolution_applies_the_chosen_candidate_through_the_write_path() {
        UUID host = ci("cloud_host", "gtest:conflict", "gtest-conflict-host",
                Map.of("instance_id", "i-gtest-conflict", "private_ip", "10.0.0.1"));
        ReconcileConflict conflict = ReconcileConflict.open(host, "private_ip", List.of(
                new Candidate("cloud_api", "10.0.0.1", null, Instant.now()),
                new Candidate("agent", "10.0.0.2", null, Instant.now())), Instant.now());
        conflictMapper.insert(conflict);

        ResponseEntity<Map> page = rest.getForEntity(
                "/api/v1/reconcile/conflicts?ci_id=" + host, Map.class);
        assertThat(((Number) page.getBody().get("total")).intValue()).isEqualTo(1);
        assertThat(((Map<?, ?>) page.getBody().get("by_status")).get("open")).isNotNull();
        Map<String, Object> item = ((List<Map<String, Object>>) page.getBody().get("items")).get(0);
        assertThat(item.get("ci_name")).isEqualTo("gtest-conflict-host");
        assertThat((List<?>) item.get("candidates")).hasSize(2);

        ResponseEntity<Map> resolved = rest.postForEntity(
                "/api/v1/reconcile/conflicts/" + conflict.id() + "/resolve",
                json(Map.of("decision", "candidate", "candidate_index", 1,
                        "comment", "以 agent 上报为准")), Map.class);
        assertThat(resolved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resolved.getBody().get("status")).isEqualTo("manual_resolved");
        assertThat((Map<String, Object>) resolved.getBody().get("resolution"))
                .containsEntry("applied", true)
                .containsEntry("source", "agent");

        ResponseEntity<Map> ci = rest.getForEntity("/api/v1/cis/" + host, Map.class);
        assertThat(((Map<?, ?>) ci.getBody().get("attrs")).get("private_ip"))
                .isEqualTo("10.0.0.2");
        assertThat(((Number) ci.getBody().get("version")).longValue()).isEqualTo(2L);

        // The manual override is a real change: it has history + audit-visible
        // provenance, and the same conflict cannot be resolved twice.
        Integer versions = jdbc.queryForObject("SELECT count(*) FROM ci_history "
                + "WHERE ci_id = CAST(? AS uuid) AND change_type = 'update'",
                Integer.class, host.toString());
        assertThat(versions).isEqualTo(1);
        ResponseEntity<Map> second = rest.postForEntity(
                "/api/v1/reconcile/conflicts/" + conflict.id() + "/resolve",
                json(Map.of("decision", "keep")), Map.class);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void conflict_ignore_requires_a_reason() {
        UUID host = ci("cloud_host", "gtest:ignore", "gtest-ignore-host",
                Map.of("instance_id", "i-gtest-ignore"));
        ReconcileConflict conflict = ReconcileConflict.open(host, "instance_id", List.of(
                new Candidate("cloud_api", "i-gtest-ignore", null, Instant.now()),
                new Candidate("agent", "i-gtest-ignore-2", null, Instant.now())), Instant.now());
        conflictMapper.insert(conflict);

        ResponseEntity<Map> missing = rest.postForEntity(
                "/api/v1/reconcile/conflicts/" + conflict.id() + "/resolve",
                json(Map.of("decision", "ignore")), Map.class);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map> ignored = rest.postForEntity(
                "/api/v1/reconcile/conflicts/" + conflict.id() + "/resolve",
                json(Map.of("decision", "ignore", "comment", "低置信度噪声")), Map.class);
        assertThat(ignored.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ignored.getBody().get("status")).isEqualTo("ignored");
    }

    @Test
    void illegal_transitions_are_rejected() {
        UUID service = ci("service", "gtest:illegal", "gtest-illegal-service",
                Map.of("service_code", "gtest-illegal", "owner", "测试负责人",
                        "sla_level", "99.9"));
        runQuality(service);
        String taskId = String.valueOf(onlyTask(service).get("id"));

        ResponseEntity<Map> close = rest.postForEntity(
                "/api/v1/governance/tasks/" + taskId + "/close", json(Map.of()), Map.class);
        assertThat(close.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<Map> verify = rest.postForEntity(
                "/api/v1/governance/tasks/" + taskId + "/verify",
                json(Map.of("passed", true)), Map.class);
        assertThat(verify.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void reconcile_discrepancies_become_idempotent_tasks() {
        discrepancySink.reconcileDiscrepancy(999, "cn-north-4", "ecs", "i-missing-1", true);
        discrepancySink.reconcileDiscrepancy(999, "cn-north-4", "ecs", "i-missing-1", true);
        discrepancySink.reconcileDiscrepancy(999, "cn-north-4", "ecs", "i-extra-1", false);

        ResponseEntity<Map> page = rest.getForEntity("/api/v1/governance/tasks?limit=100",
                Map.class);
        List<Map<String, Object>> tasks = ((List<Map<String, Object>>) page.getBody().get("items"))
                .stream().filter(task -> String.valueOf(task.get("source_key"))
                        .startsWith("reconcile:999:"))
                .toList();
        assertThat(tasks).hasSize(2);
        assertThat(tasks).anySatisfy(task -> {
            assertThat(task.get("title")).asString().contains("云上资源未纳管");
            assertThat(task.get("priority")).isEqualTo("P1");
        });
        assertThat(tasks).anySatisfy(task -> {
            assertThat(task.get("title")).asString().contains("纳管资源已不存在");
            assertThat(task.get("priority")).isEqualTo("P2");
        });
    }

    // ------------------------------------------------------------------

    private void runQuality(UUID ciId) {
        ResponseEntity<Map> run = rest.postForEntity("/api/v1/quality/run",
                json(Map.of("scope", "ci:" + ciId, "trigger", "manual")), Map.class);
        assertThat(run.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private Map<String, Object> onlyTask(UUID ciId) {
        ResponseEntity<Map> tasks = rest.getForEntity(
                "/api/v1/governance/tasks?ci_id=" + ciId, Map.class);
        List<Map<String, Object>> items = (List<Map<String, Object>>) tasks.getBody().get("items");
        return items.isEmpty() ? null : items.get(0);
    }

    private Map<String, Object> post(String path, Map<String, Object> body) {
        ResponseEntity<Map> response = rest.postForEntity(path, json(body), Map.class);
        assertThat(response.getStatusCode().is2xxSuccessful())
                .as(path + " -> " + response.getStatusCode() + " " + response.getBody())
                .isTrue();
        return response.getBody();
    }

    private UUID ci(String type, String key, String name, Map<String, Object> attrs) {
        return writeService.write(new CiWriteCommand(SOURCE, type, key, name,
                new LinkedHashMap<>(attrs), Map.of(), "gtest", List.of(), null, "in_use",
                "prod", null, null, null)).ciId();
    }

    private HttpEntity<Map<String, Object>> json(Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }

    private void reset() {
        String scope = "SELECT id FROM ci WHERE unique_key LIKE '" + PREFIX + "%'";
        jdbc.execute("DELETE FROM governance_task WHERE source_key LIKE 'reconcile:999:%'");
        jdbc.execute("DELETE FROM governance_task WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM relation WHERE src_id IN (" + scope + ") OR dst_id IN ("
                + scope + ")");
        jdbc.execute("DELETE FROM outbox_event WHERE aggregate_id IN "
                + "(SELECT id::text FROM ci WHERE unique_key LIKE '" + PREFIX + "%')");
        jdbc.execute("DELETE FROM reconcile_conflict WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM quality_issue WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM quality_run");
        jdbc.execute("DELETE FROM quality_score_snapshot");
        jdbc.execute("DELETE FROM ci_attr_version WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_history WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_lock WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci WHERE unique_key LIKE '" + PREFIX + "%'");
    }
}