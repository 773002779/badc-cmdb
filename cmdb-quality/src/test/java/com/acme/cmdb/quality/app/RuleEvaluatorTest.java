package com.acme.cmdb.quality.app;

import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.domain.Relation;
import com.acme.cmdb.quality.domain.QualityRule;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RuleEvaluatorTest {

    private final RuleEvaluator evaluator = new RuleEvaluator();
    private final FakeContext context = new FakeContext();

    @Test
    void required_attribute_is_reported_when_missing_or_blank() {
        QualityRule rule = rule("required", Map.of("attr", "owner"));

        assertThat(evaluator.evaluate(rule, ci(Map.of("owner", "李四")), context)).isEmpty();
        assertThat(evaluator.evaluate(rule, ci(Map.of("owner", "  ")), context))
                .singleElement().satisfies(violation ->
                        assertThat(violation.message()).contains("owner"));
        assertThat(evaluator.evaluate(rule, ci(Map.of()), context)).hasSize(1);
    }

    @Test
    void enum_and_regex_only_fail_on_present_values() {
        QualityRule sla = rule("enum", Map.of("attr", "sla_level",
                "allowed", List.of("99.9", "99.95")));
        assertThat(evaluator.evaluate(sla, ci(Map.of("sla_level", "99.99")), context))
                .hasSize(1);
        assertThat(evaluator.evaluate(sla, ci(Map.of("sla_level", "99.9")), context)).isEmpty();
        assertThat(evaluator.evaluate(sla, ci(Map.of()), context)).isEmpty();

        QualityRule cidr = rule("regex", Map.of("attr", "cidr",
                "pattern", "^\\d+\\.\\d+\\.\\d+\\.\\d+/\\d+$"));
        assertThat(evaluator.evaluate(cidr, ci(Map.of("cidr", "10.0.0.0/16")), context))
                .isEmpty();
        assertThat(evaluator.evaluate(cidr, ci(Map.of("cidr", "not-a-cidr")), context))
                .hasSize(1);
    }

    @Test
    void duplicate_is_delegated_to_the_run_context() {
        QualityRule rule = rule("duplicate", Map.of("attr", "instance_id"));
        CiSummary ci = ci(Map.of("instance_id", "i-1"));

        context.duplicate = true;
        assertThat(evaluator.evaluate(rule, ci, context)).hasSize(1);

        context.duplicate = false;
        assertThat(evaluator.evaluate(rule, ci, context)).isEmpty();
    }

    @Test
    void staleness_uses_the_configured_day_window() {
        QualityRule rule = rule("staleness", Map.of("days", 7));

        assertThat(evaluator.evaluate(rule, ci(Map.of(), Instant.now().minus(30,
                ChronoUnit.DAYS)), context)).hasSize(1);
        assertThat(evaluator.evaluate(rule, ci(Map.of(), Instant.now()), context)).isEmpty();
    }

    @Test
    void relation_rules_count_outgoing_edges_and_optional_target_type() {
        QualityRule runtime = rule("relation", Map.of("relation", "RUNS_ON", "min", 1));
        CiSummary service = ci(Map.of());
        Relation runsOnHost = edge("RUNS_ON");
        context.outgoing = List.of(runsOnHost);
        context.types.put(runsOnHost.dstId(), "cloud_host");

        assertThat(evaluator.evaluate(runtime, service, context)).isEmpty();

        context.outgoing = List.of();
        assertThat(evaluator.evaluate(runtime, service, context)).hasSize(1);

        QualityRule onHost = rule("relation", Map.of("relation", "RUNS_ON",
                "dst_type", "cloud_host", "min", 1));
        Relation runsOnRds = edge("RUNS_ON");
        context.outgoing = List.of(runsOnRds);
        context.types.put(runsOnRds.dstId(), "rds");
        assertThat(evaluator.evaluate(onHost, service, context)).hasSize(1);
    }

    @Test
    void forbidden_relation_is_reported_as_a_violation() {
        QualityRule rule = rule("forbidden_relation", Map.of("relation", "RUNS_ON",
                "dst_type", "rds"));
        CiSummary host = ci(Map.of("instance_id", "i-1"));

        Relation runsOnRds = edge("RUNS_ON");
        context.outgoing = List.of(runsOnRds);
        context.types.put(runsOnRds.dstId(), "rds");
        assertThat(evaluator.evaluate(rule, host, context)).hasSize(1);

        Relation runsOnHost = edge("RUNS_ON");
        context.outgoing = List.of(runsOnHost);
        context.types.put(runsOnHost.dstId(), "cloud_host");
        assertThat(evaluator.evaluate(rule, host, context)).isEmpty();
    }

    @Test
    void open_conflict_rule_uses_the_conflict_count() {
        QualityRule rule = rule("conflict", Map.of());
        CiSummary ci = ci(Map.of());

        context.conflicts = 2;
        assertThat(evaluator.evaluate(rule, ci, context)).singleElement()
                .satisfies(violation -> assertThat(violation.message()).contains("2"));

        context.conflicts = 0;
        assertThat(evaluator.evaluate(rule, ci, context)).isEmpty();
    }

    @Test
    void disabled_or_non_matching_rule_is_skipped() {
        QualityRule rule = new QualityRule(1, "r", "r", "validity", "required", "cloud_host",
                Map.of("attr", "instance_id"), "warn", false, null);
        assertThat(evaluator.evaluate(rule, ci(Map.of()), context)).isEmpty();

        QualityRule otherType = rule("required", Map.of("attr", "instance_id"),
                "k8s_pod");
        assertThat(evaluator.evaluate(otherType, ci(Map.of()), context)).isEmpty();
    }

    // ------------------------------------------------------------------

    private static QualityRule rule(String type, Map<String, Object> params) {
        return rule(type, params, "cloud_host");
    }

    private static QualityRule rule(String type, Map<String, Object> params, String target) {
        return new QualityRule(1, "rule-" + type, "Rule " + type, "validity", type, target,
                params, "warn", true, null);
    }

    private static CiSummary ci(Map<String, Object> attrs) {
        return ci(attrs, Instant.now());
    }

    private static CiSummary ci(Map<String, Object> attrs, Instant updatedAt) {
        return new CiSummary(UUID.randomUUID(), 1, "cloud_host", "host-1", "in_use", "prod",
                null, null, attrs, Map.of(), 100, new BigDecimal("1.00"), "manual", 1,
                updatedAt);
    }

    private Relation edge(String relationType) {
        long typeId = relationType.hashCode();
        context.relationTypes.put(typeId, relationType);
        return new Relation(UUID.randomUUID(), null, typeId, UUID.randomUUID(),
                UUID.randomUUID(), "manual", null, Map.of(), Instant.now(), null, "tester",
                Instant.now());
    }

    private final class FakeContext implements RuleContext {
        private boolean duplicate;
        private int conflicts;
        private List<Relation> outgoing = List.of();
        private final Map<UUID, String> types = new HashMap<>();
        private final Map<Long, String> relationTypes = new HashMap<>();

        @Override
        public int openConflicts(UUID ciId) {
            return conflicts;
        }

        @Override
        public boolean duplicate(QualityRule rule, CiSummary ci) {
            return duplicate;
        }

        @Override
        public List<Relation> outgoing(UUID ciId) {
            return outgoing;
        }

        @Override
        public String relationType(Relation relation) {
            return relationTypes.get(relation.typeId());
        }

        @Override
        public String ciType(UUID ciId) {
            return types.get(ciId);
        }
    }
}
