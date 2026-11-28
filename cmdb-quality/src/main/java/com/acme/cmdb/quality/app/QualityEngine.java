package com.acme.cmdb.quality.app;

import com.acme.cmdb.core.app.CiDetail;
import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.core.app.CiQualityService;
import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.app.ConflictQueryService;
import com.acme.cmdb.core.app.RelationService;
import com.acme.cmdb.core.domain.Relation;
import com.acme.cmdb.quality.domain.QualityRule;
import com.acme.cmdb.quality.infra.QualityIssueMapper;
import com.acme.cmdb.quality.infra.QualityRuleMapper;
import com.acme.cmdb.quality.infra.QualityRunMapper;
import com.acme.cmdb.quality.infra.QualitySnapshotMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Quality engine: evaluates the enabled rules over a scope, upserts/resolves
 * issues, recomputes CI scores and (on full runs) the type/service/system
 * snapshots.
 *
 * <p>Scoring: {@code score = max(0, 100 - Σ level weight)} with one issue per
 * (rule, CI). Weights are blocker 25 / major 12 / warn 5 / info 2. The score is
 * derived metadata and is written through {@code CiQualityService}, never as a
 * CI version bump.</p>
 */
@Service
public class QualityEngine {

    private static final Logger log = LoggerFactory.getLogger(QualityEngine.class);
    private static final Map<String, Integer> WEIGHTS = Map.of(
            "blocker", 25, "major", 12, "warn", 5, "info", 2);
    private static final Set<String> BUSINESS_TYPES =
            Set.of("business_line", "system", "module", "application", "service");
    private static final int MAX_DEPTH = 5;

    private final QualityRuleMapper ruleMapper;
    private final QualityIssueMapper issueMapper;
    private final QualityRunMapper runMapper;
    private final QualitySnapshotMapper snapshotMapper;
    private final CiQueryService ciQueryService;
    private final CiQualityService ciQualityService;
    private final ConflictQueryService conflictQueryService;
    private final RelationService relationService;
    private final RuleEvaluator evaluator;
    private final GovernanceService governanceService;
    private final int maxCis;
    private final boolean autoTask;

    public QualityEngine(QualityRuleMapper ruleMapper, QualityIssueMapper issueMapper,
                         QualityRunMapper runMapper, QualitySnapshotMapper snapshotMapper,
                         CiQueryService ciQueryService, CiQualityService ciQualityService,
                         ConflictQueryService conflictQueryService,
                         RelationService relationService, RuleEvaluator evaluator,
                         GovernanceService governanceService,
                         @Value("${cmdb.quality.max-cis:20000}") int maxCis,
                         @Value("${cmdb.quality.auto-task:true}") boolean autoTask) {
        this.ruleMapper = ruleMapper;
        this.issueMapper = issueMapper;
        this.runMapper = runMapper;
        this.snapshotMapper = snapshotMapper;
        this.ciQueryService = ciQueryService;
        this.ciQualityService = ciQualityService;
        this.conflictQueryService = conflictQueryService;
        this.relationService = relationService;
        this.evaluator = evaluator;
        this.governanceService = governanceService;
        this.maxCis = Math.max(1, maxCis);
        this.autoTask = autoTask;
    }

    public QualityRunResult run(QualityRunRequest request) {
        List<QualityRule> rules = ruleMapper.findEnabled();
        List<CiSummary> targets = loadTargets(request.scope());
        long runId = runMapper.start(request.trigger(), request.scope());
        int opened = 0;
        int resolved = 0;
        try {
            Map<UUID, Integer> conflicts = rules.stream()
                    .anyMatch(rule -> "conflict".equals(rule.ruleType()))
                    ? conflictQueryService.openCountsByCi() : Map.of();
            Map<UUID, String> typeCache = new HashMap<>();
            java.util.function.Function<UUID, String> typeResolver = id -> {
                if (typeCache.containsKey(id)) {
                    return typeCache.get(id);
                }
                try {
                    String type = ciQueryService.get(id).typeCode();
                    typeCache.put(id, type);
                    return type;
                } catch (RuntimeException e) {
                    typeCache.put(id, null);
                    return null;
                }
            };
            Context context = new Context(targets, rules, conflicts, relationService,
                    typeResolver);
            Map<UUID, Integer> scores = new HashMap<>();
            Map<UUID, Integer> issueCounts = new HashMap<>();
            for (CiSummary ci : targets) {
                int penalty = 0;
                int issueCount = 0;
                for (QualityRule rule : rules) {
                    if (!rule.appliesTo(ci.typeCode())) {
                        continue;
                    }
                    List<RuleEvaluator.Violation> violations =
                            evaluator.evaluate(rule, ci, context);
                    if (violations.isEmpty()) {
                        resolved += issueMapper.resolve(rule.id(), ci.id());
                        continue;
                    }
                    if (issueMapper.isIgnored(rule.id(), ci.id())) {
                        // Accepted risk: keep the row ignored and do not penalise.
                        continue;
                    }
                    issueCount++;
                    penalty += WEIGHTS.getOrDefault(rule.level(), 2);
                    Map<String, Object> detail = new LinkedHashMap<>(
                            violations.get(0).detail());
                    detail.put("message", violations.get(0).message());
                    detail.put("ci_name", ci.name());
                    detail.put("ci_type", ci.typeCode());
                    detail.put("violations", violations.size());
                    QualityIssueMapper.Upsert upsert = issueMapper.upsert(rule.id(), ci.id(),
                            rule.level(), rule.dimension(), detail);
                    if (upsert.inserted()) {
                        opened++;
                        // High-severity violations enter the governance loop
                        // by themselves; warn/info stay console-only.
                        if (autoTask && ("blocker".equals(rule.level())
                                || "major".equals(rule.level()))) {
                            governanceService.autoOpen(upsert.id(), ci.id(),
                                    rule.name() + " · " + ci.name(),
                                    violations.get(0).message(), rule.level());
                        }
                    }
                }
                int score = Math.max(0, 100 - penalty);
                scores.put(ci.id(), score);
                issueCounts.put(ci.id(), issueCount);
                if (!Objects.equals(ci.qualityScore(), score)) {
                    ciQualityService.recordScore(ci.id(), score);
                }
            }
            if ("all".equals(request.scope())) {
                recomputeSnapshots(targets, scores, issueCounts);
            }
            runMapper.finish(runId, rules.size(), targets.size(), opened, resolved,
                    "success", null);
            log.info("Quality run {} scope={} rules={} evaluated={} opened={} resolved={}",
                    runId, request.scope(), rules.size(), targets.size(), opened, resolved);
            return new QualityRunResult(runId, request.scope(), request.trigger(),
                    rules.size(), targets.size(), opened, resolved, "success");
        } catch (RuntimeException e) {
            runMapper.finish(runId, rules.size(), targets.size(), opened, resolved,
                    "failed", e.getMessage());
            log.warn("Quality run {} failed: {}", runId, e.getMessage());
            throw e;
        }
    }

    // ------------------------------------------------------------------

    private List<CiSummary> loadTargets(String scope) {
        List<CiSummary> targets = new ArrayList<>();
        if (scope.startsWith("ci:")) {
            UUID id = UUID.fromString(scope.substring(3));
            CiDetail detail = ciQueryService.get(id);
            targets.add(new CiSummary(detail.id(), detail.typeId(), detail.typeCode(),
                    detail.name(), detail.status(), detail.env(), detail.ownerId(),
                    detail.orgUnitId(), detail.attrs(), detail.tags(), detail.qualityScore(),
                    detail.confidence(), detail.source(), detail.version(), detail.updatedAt()));
            return targets;
        }
        Set<String> types = "all".equals(scope) ? Set.of() : Set.of(scope);
        ciQueryService.forEachCi(ci -> {
            if (targets.size() >= maxCis) {
                return;
            }
            if (types.isEmpty() || types.contains(ci.typeCode())) {
                targets.add(ci);
            }
        });
        if (targets.size() >= maxCis) {
            log.warn("Quality run capped at {} CIs; narrow the scope or raise "
                    + "cmdb.quality.max-cis", maxCis);
        }
        return targets;
    }

    private void recomputeSnapshots(List<CiSummary> targets, Map<UUID, Integer> scores,
                                    Map<UUID, Integer> issueCounts) {
        Map<String, int[]> typeAggregates = new LinkedHashMap<>();
        Map<UUID, Integer> serviceScores = new LinkedHashMap<>();
        Map<UUID, int[]> systemAggregates = new LinkedHashMap<>();
        Map<UUID, String> types = new HashMap<>();
        for (CiSummary ci : targets) {
            types.put(ci.id(), ci.typeCode());
        }

        for (CiSummary ci : targets) {
            int score = scores.getOrDefault(ci.id(), 100);
            int issues = issueCounts.getOrDefault(ci.id(), 0);
            int[] aggregate = typeAggregates.computeIfAbsent(ci.typeCode(),
                    key -> new int[3]);
            aggregate[0] += score;
            aggregate[1]++;
            aggregate[2] += issues;

            if ("service".equals(ci.typeCode())) {
                int serviceScore = attachmentsAverage(ci, scores, types);
                serviceScores.put(ci.id(), serviceScore);
                UUID system = systemAncestor(ci.id(), types);
                if (system != null) {
                    int[] systemAggregate = systemAggregates.computeIfAbsent(system,
                            key -> new int[3]);
                    systemAggregate[0] += serviceScore;
                    systemAggregate[1]++;
                    systemAggregate[2] += issues;
                }
            }
        }

        List<QualitySnapshotMapper.ScoreRow> rows = new ArrayList<>();
        typeAggregates.forEach((type, aggregate) -> rows.add(new QualitySnapshotMapper.ScoreRow(
                "type", type, aggregate[0] / aggregate[1], aggregate[2])));
        serviceScores.forEach((serviceId, score) -> rows.add(new QualitySnapshotMapper.ScoreRow(
                "service", serviceId.toString(), score,
                issueCounts.getOrDefault(serviceId, 0))));
        systemAggregates.forEach((systemId, aggregate) ->
                rows.add(new QualitySnapshotMapper.ScoreRow("system", systemId.toString(),
                        aggregate[0] / aggregate[1], aggregate[2])));
        snapshotMapper.replaceToday(rows);
    }

    private int attachmentsAverage(CiSummary service, Map<UUID, Integer> scores,
                                   Map<UUID, String> types) {
        List<UUID> attached = new ArrayList<>();
        for (Relation relation : relationService.activeByCi(service.id(), true)) {
            String type = types.get(relation.dstId());
            if (type != null && !BUSINESS_TYPES.contains(type)) {
                attached.add(relation.dstId());
            }
        }
        if (attached.isEmpty()) {
            return scores.getOrDefault(service.id(), 100);
        }
        int sum = 0;
        int count = 0;
        for (UUID id : attached) {
            if (scores.containsKey(id)) {
                sum += scores.get(id);
                count++;
            }
        }
        return count == 0 ? scores.getOrDefault(service.id(), 100) : sum / count;
    }

    private UUID systemAncestor(UUID serviceId, Map<UUID, String> types) {
        Set<UUID> visited = new HashSet<>();
        Deque<UUID> queue = new ArrayDeque<>();
        queue.add(serviceId);
        visited.add(serviceId);
        for (int depth = 0; depth < MAX_DEPTH && !queue.isEmpty(); depth++) {
            int size = queue.size();
            for (int i = 0; i < size; i++) {
                UUID current = queue.poll();
                for (Relation relation : relationService.activeByCi(current, false)) {
                    if (!"CONTAINS".equals(relationService.typeCodeOf(relation.typeId()))) {
                        continue;
                    }
                    UUID parent = relation.srcId();
                    if (!visited.add(parent)) {
                        continue;
                    }
                    if ("system".equals(types.get(parent))) {
                        return parent;
                    }
                    queue.add(parent);
                }
            }
        }
        return null;
    }

    /** Per-run caches: duplicates, conflicts, relations and endpoint types. */
    private static final class Context implements RuleContext {
        private final Map<UUID, Integer> conflicts;
        private final Map<Long, Map<String, Integer>> duplicates = new HashMap<>();
        private final Map<UUID, List<Relation>> relations = new HashMap<>();
        private final Map<Long, String> relationTypes = new HashMap<>();
        private final RelationService relationService;
        private final java.util.function.Function<UUID, String> typeResolver;

        private Context(List<CiSummary> targets, List<QualityRule> rules,
                        Map<UUID, Integer> conflicts, RelationService relationService,
                        java.util.function.Function<UUID, String> typeResolver) {
            this.conflicts = conflicts;
            this.relationService = relationService;
            this.typeResolver = typeResolver;
            for (QualityRule rule : rules) {
                if (!"duplicate".equals(rule.ruleType())) {
                    continue;
                }
                Object attr = rule.params().get("attr");
                if (attr == null) {
                    continue;
                }
                Map<String, Integer> counts = new HashMap<>();
                for (CiSummary ci : targets) {
                    if (!rule.appliesTo(ci.typeCode())) {
                        continue;
                    }
                    Object value = ci.attrs().get(attr.toString());
                    if (value != null && !value.toString().isBlank()) {
                        counts.merge(value.toString(), 1, Integer::sum);
                    }
                }
                duplicates.put(rule.id(), counts);
            }
        }

        @Override
        public int openConflicts(UUID ciId) {
            return conflicts.getOrDefault(ciId, 0);
        }

        @Override
        public boolean duplicate(QualityRule rule, CiSummary ci) {
            Object attr = rule.params().get("attr");
            if (attr == null) {
                return false;
            }
            Object value = ci.attrs().get(attr.toString());
            if (value == null || value.toString().isBlank()) {
                return false;
            }
            Map<String, Integer> counts = duplicates.getOrDefault(rule.id(), Map.of());
            return counts.getOrDefault(value.toString(), 0) > 1;
        }

        @Override
        public List<Relation> outgoing(UUID ciId) {
            return relations.computeIfAbsent(ciId, id -> relationService.activeByCi(id, true));
        }

        @Override
        public String relationType(Relation relation) {
            return relationTypes.computeIfAbsent(relation.typeId(),
                    id -> relationService.typeCodeOf(id));
        }

        @Override
        public String ciType(UUID ciId) {
            return typeResolver.apply(ciId);
        }
    }
}
