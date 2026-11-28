package com.acme.cmdb.quality.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.app.CiQualityService;
import com.acme.cmdb.core.app.CiQualityStats;
import com.acme.cmdb.quality.domain.QualityIssueView;
import com.acme.cmdb.quality.domain.QualityRule;
import com.acme.cmdb.quality.infra.QualityIssueMapper;
import com.acme.cmdb.quality.infra.QualityRuleMapper;
import com.acme.cmdb.quality.infra.QualityRunMapper;
import com.acme.cmdb.quality.infra.QualitySnapshotMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Read/administration surface of the quality engine. */
@Service
public class QualityService {

    private static final Set<String> DIMENSIONS = Set.of("completeness", "accuracy",
            "consistency", "uniqueness", "timeliness", "validity");
    private static final Set<String> RULE_TYPES = Set.of("required", "enum", "regex",
            "duplicate", "staleness", "relation", "forbidden_relation", "conflict");
    private static final Set<String> LEVELS = Set.of("blocker", "major", "warn", "info");

    private final QualityRuleMapper ruleMapper;
    private final QualityIssueMapper issueMapper;
    private final QualityRunMapper runMapper;
    private final QualitySnapshotMapper snapshotMapper;
    private final QualityEngine engine;
    private final CiQualityService ciQualityService;

    public QualityService(QualityRuleMapper ruleMapper, QualityIssueMapper issueMapper,
                          QualityRunMapper runMapper, QualitySnapshotMapper snapshotMapper,
                          QualityEngine engine, CiQualityService ciQualityService) {
        this.ruleMapper = ruleMapper;
        this.issueMapper = issueMapper;
        this.runMapper = runMapper;
        this.snapshotMapper = snapshotMapper;
        this.engine = engine;
        this.ciQualityService = ciQualityService;
    }

    public List<QualityRule> rules() {
        return ruleMapper.findAll();
    }

    public QualityRule createRule(RuleCommand command) {
        validate(command);
        QualityRule rule = new QualityRule(0, command.code().trim(), command.name().trim(),
                command.dimension(), command.ruleType(), command.targetType() == null
                || command.targetType().isBlank() ? "*" : command.targetType().trim(),
                command.params(), command.level(), command.enabled() == null || command.enabled(),
                command.description());
        try {
            long id = ruleMapper.insert(rule);
            return ruleMapper.findById(id).orElseThrow();
        } catch (DuplicateKeyException e) {
            throw new CmdbException(ErrorCode.DUPLICATE, "Rule code already exists: "
                    + command.code());
        }
    }

    public QualityRunResult run(QualityRunRequest request) {
        return engine.run(request);
    }

    public IssuePage issues(IssueFilter filter) {
        return new IssuePage(issueMapper.find(filter), issueMapper.count(filter),
                filter.limit(), filter.offset());
    }

    public void ignore(UUID issueId, String operator) {
        if (issueMapper.ignore(issueId, operator) == 0) {
            throw new CmdbException(ErrorCode.NOT_FOUND, "Open quality issue not found: "
                    + issueId);
        }
    }

    public List<QualitySnapshotMapper.ScoreRow> todayScores() {
        return snapshotMapper.today();
    }

    public List<QualityRunMapper.RunView> recentRuns(int limit) {
        return runMapper.recent(limit);
    }

    public QualityDashboard dashboard() {
        CiQualityStats stats = ciQualityService.stats();
        Map<String, Integer> byLevel = issueMapper.countsBy("level");
        int open = byLevel.values().stream().mapToInt(Integer::intValue).sum();
        QualityIssueMapper.Closure closure = issueMapper.closure(30);
        double closureRate = closure.total() == 0 ? 0d
                : Math.round(closure.resolved() * 1000d / closure.total()) / 10d;
        double coverage = stats.total() == 0 ? 0d
                : Math.round(stats.scored() * 1000d / stats.total()) / 10d;
        double timeliness = stats.total() == 0 ? 0d
                : Math.round(stats.freshWithin7Days() * 1000d / stats.total()) / 10d;
        return new QualityDashboard((int) Math.round(stats.averageScore()), stats.total(),
                stats.scored(), coverage, timeliness, open, byLevel,
                issueMapper.countsBy("dimension"), closureRate,
                issueMapper.topRules(5), snapshotMapper.trend(14), runMapper.recent(3));
    }

    private static void validate(RuleCommand command) {
        if (command.code() == null || command.code().isBlank()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "code is required");
        }
        if (command.name() == null || command.name().isBlank()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "name is required");
        }
        if (!DIMENSIONS.contains(command.dimension())) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "dimension must be one of " + DIMENSIONS);
        }
        if (!RULE_TYPES.contains(command.ruleType())) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "rule_type must be one of " + RULE_TYPES);
        }
        if (!LEVELS.contains(command.level())) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "level must be one of " + LEVELS);
        }
    }
}
