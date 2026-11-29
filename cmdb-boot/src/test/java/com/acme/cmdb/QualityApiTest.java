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
 * End-to-end quality engine: rules produce issues, scores are persisted, the
 * dashboard aggregates, ignore is respected by the next run and rule creation
 * works through the API.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class QualityApiTest extends PostgresTestBase {

    private static final String PREFIX = "qtest:";
    private static final String SOURCE = "manual";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CiWriteService writeService;
    @Autowired
    private RelationService relationService;

    private UUID hostA;
    private UUID hostB;
    private UUID service;
    private UUID rds;

    @BeforeEach
    void setUp() {
        reset();
        rds = ci("rds", "qtest:rds", "qtest-db",
                Map.of("instance_id", "rds-qtest-1", "engine", "mysql"));
        hostA = ci("cloud_host", "qtest:host-a", "qtest-host-a",
                Map.of("instance_id", "dup-qtest-1"));
        hostB = ci("cloud_host", "qtest:host-b", "qtest-host-b",
                Map.of("instance_id", "dup-qtest-1"));
        service = ci("service", "qtest:svc", "qtest-service",
                Map.of("service_code", "qtest-service", "owner", "测试负责人",
                        "sla_level", "99.9"));

        relationService.create(CreateRelationCmd.of("RUNS_ON", hostA, rds, SOURCE));
        jdbc.update("UPDATE ci SET updated_at = now() - interval '30 days' "
                + "WHERE id = CAST(? AS uuid)", hostA.toString());
        jdbc.update("""
                INSERT INTO reconcile_conflict (id, ci_id, attr_code, candidates, status)
                VALUES (gen_random_uuid(), CAST(? AS uuid), 'private_ip',
                        CAST('[{"source":"cloud_api","value":"10.0.0.1"}]' AS jsonb), 'open')
                """, hostA.toString());
    }

    @AfterEach
    void cleanUp() {
        reset();
    }

    @Test
    void run_opens_issues_scores_cis_and_the_dashboard_reflects_them() {
        ResponseEntity<Map> run = rest.postForEntity("/api/v1/quality/run",
                json(Map.of("scope", "all", "trigger", "manual")), Map.class);
        assertThat(run.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) run.getBody().get("opened")).intValue()).isGreaterThanOrEqualTo(4);

        List<Map<String, Object>> issues = issues("open");
        assertThat(codesFor(issues, service)).contains("service_runtime_required");
        assertThat(codesFor(issues, hostA))
                .contains("host_duplicate_instance", "host_cannot_run_on_rds",
                        "ci_open_conflict", "host_stale");

        assertThat(score(service)).isEqualTo(88);   // 100 - major 12
        assertThat(score(hostA)).isEqualTo(46);     // blocker 25 + 12 + 12 + warn 5
        assertThat(score(hostB)).isEqualTo(75);     // duplicate blocker only

        ResponseEntity<Map> dashboard = rest.getForEntity("/api/v1/quality/dashboard", Map.class);
        assertThat(dashboard.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) dashboard.getBody().get("total_cis")).intValue())
                .isGreaterThanOrEqualTo(4);
        assertThat(((Number) dashboard.getBody().get("open_issues")).intValue())
                .isGreaterThanOrEqualTo(4);
        assertThat((List<?>) dashboard.getBody().get("top_rules")).isNotEmpty();
        assertThat((List<?>) dashboard.getBody().get("trend")).isNotEmpty();

        ResponseEntity<List> scores = rest.getForEntity("/api/v1/quality/scores", List.class);
        assertThat(scores.getBody()).anySatisfy(row ->
                assertThat(((Map<?, ?>) row).get("scope_type")).isEqualTo("type"));
    }

    @Test
    void ignoring_an_issue_removes_its_penalty_on_the_next_run() {
        rest.postForEntity("/api/v1/quality/run",
                json(Map.of("scope", "all", "trigger", "manual")), Map.class);
        Map<String, Object> runtimeIssue = issues("open").stream()
                .filter(issue -> "service_runtime_required"
                        .equals(issue.get("rule_code")))
                .filter(issue -> service.toString().equals(issue.get("ci_id")))
                .findFirst().orElseThrow();

        ResponseEntity<Void> ignored = rest.postForEntity(
                "/api/v1/quality/issues/" + runtimeIssue.get("id") + "/ignore", null,
                Void.class);
        assertThat(ignored.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        rest.postForEntity("/api/v1/quality/run",
                json(Map.of("scope", "all", "trigger", "manual")), Map.class);

        assertThat(codesFor(issues("ignored"), service)).contains("service_runtime_required");
        assertThat(codesFor(issues("open"), service)).doesNotContain("service_runtime_required");
        assertThat(score(service)).isEqualTo(100);
    }

    @Test
    void rules_can_be_created_and_listed() {
        ResponseEntity<Map> created = rest.postForEntity("/api/v1/quality/rules", json(Map.of(
                "code", "qtest_instance_prefix",
                "name", "实例 ID 前缀检查",
                "dimension", "validity",
                "rule_type", "regex",
                "target_type", "cloud_host",
                "params", Map.of("attr", "instance_id", "pattern", "^i-.*"),
                "level", "info")), Map.class);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody().get("code")).isEqualTo("qtest_instance_prefix");

        ResponseEntity<List> rules = rest.getForEntity("/api/v1/quality/rules", List.class);
        assertThat(rules.getBody()).anySatisfy(row ->
                assertThat(((Map<?, ?>) row).get("code")).isEqualTo("qtest_instance_prefix"));
    }

    @Test
    void accuracy_sampling_freezes_values_and_derives_the_verdict() {
        ResponseEntity<Map> generated = rest.postForEntity(
                "/api/v1/quality/samples/generate",
                json(Map.of("period", "2099-01", "per_type", 1000)), Map.class);
        assertThat(generated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Number) generated.getBody().get("generated")).intValue())
                .isGreaterThanOrEqualTo(2);

        // Re-running the same period samples nothing new.
        ResponseEntity<Map> again = rest.postForEntity("/api/v1/quality/samples/generate",
                json(Map.of("period", "2099-01", "per_type", 1000)), Map.class);
        assertThat(((Number) again.getBody().get("generated")).intValue()).isZero();

        List<Map<String, Object>> samples = samples("2099-01");
        assertThat(samples).isNotEmpty();
        Map<String, Object> sample = samples.stream()
                .filter(row -> row.get("system_value") != null).findFirst().orElseThrow();
        String sampleId = String.valueOf(sample.get("id"));

        ResponseEntity<Map> correct = rest.exchange("/api/v1/quality/samples/" + sampleId,
                HttpMethod.PUT, json(Map.of("actual_value", sample.get("system_value"),
                        "note", "与源系统一致")), Map.class);
        assertThat(correct.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(correct.getBody().get("verified")).isEqualTo(true);
        assertThat(correct.getBody().get("status")).isEqualTo("correct");

        Map<String, Object> other = samples.stream()
                .filter(row -> row.get("system_value") != null)
                .filter(row -> !sampleId.equals(String.valueOf(row.get("id"))))
                .findFirst().orElseThrow();
        ResponseEntity<Map> wrong = rest.exchange(
                "/api/v1/quality/samples/" + other.get("id"), HttpMethod.PUT,
                json(Map.of("actual_value", "definitely-not-the-value")), Map.class);
        assertThat(wrong.getBody().get("verified")).isEqualTo(false);
        assertThat(wrong.getBody().get("status")).isEqualTo("incorrect");

        ResponseEntity<Map> accuracy = rest.getForEntity(
                "/api/v1/quality/accuracy?period=2099-01", Map.class);
        assertThat(((Number) accuracy.getBody().get("checked")).intValue()).isEqualTo(2);
        assertThat(((Number) accuracy.getBody().get("correct")).intValue()).isEqualTo(1);
        assertThat(((Number) accuracy.getBody().get("rate")).doubleValue()).isEqualTo(50.0);
        assertThat((List<?>) accuracy.getBody().get("by_type")).isNotEmpty();

        // A verified sample is frozen.
        ResponseEntity<Map> frozen = rest.exchange("/api/v1/quality/samples/" + sampleId,
                HttpMethod.PUT, json(Map.of("actual_value", "x")), Map.class);
        assertThat(frozen.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    // ------------------------------------------------------------------

    @Test
    void daily_reports_are_frozen_exportable_and_subscribable() {
        ResponseEntity<Map> subscription = rest.postForEntity(
                "/api/v1/quality/report-subscriptions", json(Map.of(
                        "name", "qtest:治理组",
                        "period_type", "daily",
                        "recipients", "qa@example.com")), Map.class);
        assertThat(subscription.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(subscription.getBody().get("enabled")).isEqualTo(true);

        ResponseEntity<Map> generated = rest.postForEntity("/api/v1/quality/reports/generate",
                json(Map.of("period_type", "daily", "date", "2099-01-15")), Map.class);
        assertThat(generated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(generated.getBody().get("period_start")).isEqualTo("2099-01-15");
        Map<String, Object> payload = (Map<String, Object>) generated.getBody().get("payload");
        assertThat(payload).containsKeys("average_score", "open_issues", "accuracy",
                "governance", "top_rules");
        long reportId = ((Number) generated.getBody().get("id")).longValue();

        // Regenerating the same period replaces the frozen payload, same row.
        ResponseEntity<Map> again = rest.postForEntity("/api/v1/quality/reports/generate",
                json(Map.of("period_type", "daily", "date", "2099-01-15")), Map.class);
        assertThat(((Number) again.getBody().get("id")).longValue()).isEqualTo(reportId);

        ResponseEntity<List> reports = rest.getForEntity(
                "/api/v1/quality/reports?period_type=daily", List.class);
        assertThat(reports.getBody()).anySatisfy(row ->
                assertThat(((Map<?, ?>) row).get("period_start")).isEqualTo("2099-01-15"));

        ResponseEntity<String> csv = rest.getForEntity(
                "/api/v1/quality/reports/" + reportId + "/export", String.class);
        assertThat(csv.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(csv.getHeaders().getContentType().toString()).contains("text/csv");
        assertThat(csv.getBody()).contains("report,period_type,daily")
                .contains("accuracy.rate").contains("governance.open");

        // No mail host is configured in tests: the delivery is recorded as skipped,
        // never silently dropped.
        Integer skipped = jdbc.queryForObject("SELECT count(*) FROM quality_report_delivery "
                + "WHERE report_id = ? AND status = 'skipped'", Integer.class, reportId);
        assertThat(skipped).isEqualTo(2);   // two generations

        ResponseEntity<List> subscriptions = rest.getForEntity(
                "/api/v1/quality/report-subscriptions", List.class);
        assertThat(subscriptions.getBody()).anySatisfy(row ->
                assertThat(((Map<?, ?>) row).get("name")).isEqualTo("qtest:治理组"));
    }

    // ------------------------------------------------------------------

    private List<Map<String, Object>> samples(String period) {
        ResponseEntity<Map> page = rest.getForEntity("/api/v1/quality/samples?period=" + period
                + "&limit=200", Map.class);
        return (List<Map<String, Object>>) page.getBody().get("items");
    }

    private List<Map<String, Object>> issues(String status) {
        ResponseEntity<Map> page = rest.getForEntity(
                "/api/v1/quality/issues?status=" + status + "&limit=200", Map.class);
        return (List<Map<String, Object>>) page.getBody().get("items");
    }

    private static List<String> codesFor(List<Map<String, Object>> issues, UUID ciId) {
        return issues.stream()
                .filter(issue -> ciId.toString().equals(issue.get("ci_id")))
                .map(issue -> String.valueOf(issue.get("rule_code")))
                .toList();
    }

    private int score(UUID ciId) {
        return jdbc.queryForObject("SELECT quality_score FROM ci WHERE id = CAST(? AS uuid)",
                Integer.class, ciId.toString());
    }

    private UUID ci(String type, String key, String name, Map<String, Object> attrs) {
        CiWriteResult result = writeService.write(new CiWriteCommand(SOURCE, type, key, name,
                new LinkedHashMap<>(attrs), Map.of(), "qtest", List.of(), null, "in_use",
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
        jdbc.execute("DELETE FROM governance_task WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM relation WHERE src_id IN (" + scope + ") OR dst_id IN ("
                + scope + ")");
        jdbc.execute("DELETE FROM outbox_event WHERE aggregate_id IN "
                + "(SELECT id::text FROM ci WHERE unique_key LIKE '" + PREFIX + "%')");
        jdbc.execute("DELETE FROM reconcile_conflict WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM quality_sample WHERE period = '2099-01'");
        jdbc.execute("DELETE FROM quality_report WHERE period_start = '2099-01-15'");
        jdbc.execute("DELETE FROM quality_report_subscription WHERE name LIKE 'qtest:%'");
        jdbc.execute("DELETE FROM quality_issue WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM quality_run");
        jdbc.execute("DELETE FROM quality_score_snapshot");
        jdbc.execute("DELETE FROM ci_attr_version WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_history WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci_lock WHERE ci_id IN (" + scope + ")");
        jdbc.execute("DELETE FROM ci WHERE unique_key LIKE '" + PREFIX + "%'");
        jdbc.execute("DELETE FROM quality_rule WHERE code = 'qtest_instance_prefix'");
    }
}
