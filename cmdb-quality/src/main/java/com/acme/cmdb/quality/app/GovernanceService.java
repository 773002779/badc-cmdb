package com.acme.cmdb.quality.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.common.governance.DiscrepancySink;
import com.acme.cmdb.core.domain.UuidV7;
import com.acme.cmdb.quality.domain.GovernanceTask;
import com.acme.cmdb.quality.domain.QualityIssueView;
import com.acme.cmdb.quality.infra.GovernanceTaskMapper;
import com.acme.cmdb.quality.infra.QualityIssueMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Governance loop (M2-3): quality issue / CI -> task -> assign -> fix ->
 * verify -> close, with SLA due dates and an event trail.
 *
 * <p>Blocker/major issues get a task automatically when the quality engine
 * opens them ({@link #autoOpen}); the console can convert any other issue or
 * create a task by hand. Closing is only possible after a fix, and a passed
 * review resolves the linked issue - if the violation persists the next quality
 * run reopens it, so "closed" never hides an unfixed defect.</p>
 */
@Service
public class GovernanceService implements DiscrepancySink {

    private static final Set<String> PRIORITIES = Set.of("P0", "P1", "P2", "P3");
    private static final Map<String, String> LEVEL_PRIORITY = Map.of(
            "blocker", "P0", "major", "P1", "warn", "P2", "info", "P3");
    private static final Map<String, Duration> SLA = Map.of(
            "P0", Duration.ofHours(24),
            "P1", Duration.ofHours(72),
            "P2", Duration.ofDays(7),
            "P3", Duration.ofDays(14));
    private static final int MAX_TITLE = 256;

    private final GovernanceTaskMapper taskMapper;
    private final QualityIssueMapper issueMapper;

    public GovernanceService(GovernanceTaskMapper taskMapper, QualityIssueMapper issueMapper) {
        this.taskMapper = taskMapper;
        this.issueMapper = issueMapper;
    }

    // ------------------------------------------------------------------
    // Queries
    // ------------------------------------------------------------------

    public TaskPage tasks(TaskFilter filter) {
        return taskMapper.find(filter);
    }

    public TaskDetail detail(UUID id) {
        return new TaskDetail(require(id), taskMapper.events(id));
    }

    public GovernanceMetrics metrics() {
        GovernanceTaskMapper.Counters counters = taskMapper.counters();
        int denominator = counters.closed() + counters.open();
        double closedRate = denominator == 0 ? 0d
                : Math.round(counters.closed() * 1000d / denominator) / 10d;
        double avgHours = Math.round(counters.avgResolutionHours() * 10d) / 10d;
        return new GovernanceMetrics(counters.total(), counters.open(), counters.overdue(),
                counters.closed(), closedRate, avgHours, taskMapper.countsByStatus(),
                taskMapper.activeCountsByPriority(), counters.createdLastWeek(),
                counters.closedLastWeek());
    }

    // ------------------------------------------------------------------
    // Creation
    // ------------------------------------------------------------------

    /** Manual creation; with an issue id it is idempotent while a task is open. */
    @Transactional
    public GovernanceTask create(TaskCommand command, String operator) {
        if (command == null) {
            throw invalid("task payload is required");
        }
        QualityIssueView issue = null;
        if (command.issueId() != null) {
            var existing = taskMapper.findOpenByIssue(command.issueId());
            if (existing.isPresent()) {
                return existing.get();
            }
            issue = issueMapper.findById(command.issueId()).orElseThrow(() ->
                    new CmdbException(ErrorCode.NOT_FOUND,
                            "Quality issue not found: " + command.issueId()));
        }
        String title = command.title();
        if (title == null || title.isBlank()) {
            if (issue == null) {
                throw invalid("title is required when no issue_id is given");
            }
            title = issue.ruleName() + " · " + (issue.ciName() == null
                    ? issue.ciId().toString() : issue.ciName());
        }
        title = title.trim();
        if (title.length() > MAX_TITLE) {
            throw invalid("title must be at most " + MAX_TITLE + " characters");
        }
        String priority = command.priority() == null || command.priority().isBlank()
                ? defaultPriority(issue) : command.priority().trim().toUpperCase();
        if (!PRIORITIES.contains(priority)) {
            throw invalid("priority must be one of " + PRIORITIES);
        }
        String assignee = blankToNull(command.assignee());
        UUID ciId = command.ciId() != null ? command.ciId()
                : issue == null ? null : issue.ciId();
        Instant now = Instant.now();
        Instant dueAt = command.dueAt() != null ? command.dueAt() : now.plus(SLA.get(priority));
        String description = command.description() == null || command.description().isBlank()
                ? issue == null ? null : issue.message() : command.description().trim();
        String status = assignee == null ? GovernanceTask.OPEN : GovernanceTask.ASSIGNED;

        GovernanceTask task = new GovernanceTask(UuidV7.generate(), null,
                command.issueId(), ciId, null, title, description, assignee, status, priority,
                dueAt, null, null, operator, now, now, false);
        if (!taskMapper.insertIfAbsent(task)) {
            // The issue already has an open task (concurrent convert or a
            // repeated quality run): stay idempotent.
            return command.issueId() == null ? require(task.id())
                    : taskMapper.findOpenByIssue(command.issueId()).orElseThrow();
        }
        taskMapper.addEvent(task.id(), "create", null, status, operator,
                issue == null ? null : "来自质量问题");
        return require(task.id());
    }

    /** Auto task for a blocker/major issue opened by the quality engine. */
    @Transactional
    public GovernanceTask autoOpen(UUID issueId, UUID ciId, String title, String description,
                                   String level) {
        var existing = taskMapper.findOpenByIssue(issueId);
        if (existing.isPresent()) {
            return existing.get();
        }
        return create(new TaskCommand(issueId, ciId, title, description, null,
                LEVEL_PRIORITY.getOrDefault(level, "P2"), null), "quality-engine");
    }

    /**
     * Reconcile differences become tasks keyed by account/region/type/resource
     * and kind, so a daily run never duplicates an open task. Missing cloud
     * resources are P1 (unmanaged assets), stale CMDB rows are P2.
     */
    @Override
    @Transactional
    public void reconcileDiscrepancy(long accountId, String region, String resourceType,
                                     String resourceId, boolean missing) {
        String key = "reconcile:" + accountId + ':' + region + ':' + resourceType + ':'
                + resourceId + ':' + (missing ? "missing" : "extra");
        String title = truncate((missing ? "云上资源未纳管 · " : "纳管资源已不存在 · ")
                + resourceType + '/' + resourceId);
        String priority = missing ? "P1" : "P2";
        Instant now = Instant.now();
        GovernanceTask task = new GovernanceTask(UuidV7.generate(), key, null, null, null,
                title, "账号 " + accountId + " / " + region + " 对账差异", null,
                GovernanceTask.OPEN, priority, now.plus(SLA.get(priority)), null, null,
                "reconcile", now, now, false);
        if (taskMapper.insertIfAbsent(task)) {
            taskMapper.addEvent(task.id(), "create", null, GovernanceTask.OPEN, "reconcile",
                    "来自云上对账差异");
        }
    }

    private static String truncate(String value) {
        return value.length() <= MAX_TITLE ? value : value.substring(0, MAX_TITLE);
    }

    // ------------------------------------------------------------------
    // Transitions
    // ------------------------------------------------------------------

    @Transactional
    public GovernanceTask assign(UUID id, TaskAction action, String operator) {
        GovernanceTask task = require(id);
        requireActive(task);
        if (!Set.of(GovernanceTask.OPEN, GovernanceTask.ASSIGNED, GovernanceTask.FIXED)
                .contains(task.status())) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Task cannot be assigned from status " + task.status());
        }
        String assignee = blankToNull(action == null ? null : action.assignee());
        if (assignee == null) {
            throw invalid("assignee is required");
        }
        return move(task, "assign", GovernanceTask.ASSIGNED, assignee, comment(action), operator);
    }

    @Transactional
    public GovernanceTask fix(UUID id, TaskAction action, String operator) {
        GovernanceTask task = require(id);
        requireStatus(task, Set.of(GovernanceTask.OPEN, GovernanceTask.ASSIGNED), GovernanceTask.FIXED);
        return move(task, "fix", GovernanceTask.FIXED, null, comment(action), operator);
    }

    @Transactional
    public GovernanceTask verify(UUID id, TaskAction action, String operator) {
        GovernanceTask task = require(id);
        requireStatus(task, Set.of(GovernanceTask.FIXED),
                GovernanceTask.VERIFIED);
        if (action == null || action.passed() == null) {
            throw invalid("passed is required (true = review passed)");
        }
        if (action.passed()) {
            GovernanceTask verified = move(task, "verify", GovernanceTask.VERIFIED, null,
                    comment(action), operator);
            if (task.issueId() != null) {
                issueMapper.resolveById(task.issueId());
            }
            return verified;
        }
        if (isBlank(comment(action))) {
            throw invalid("comment is required when the review fails");
        }
        return move(task, "verify", GovernanceTask.OPEN, null, comment(action), operator);
    }

    @Transactional
    public GovernanceTask close(UUID id, TaskAction action, String operator) {
        GovernanceTask task = require(id);
        requireStatus(task, Set.of(GovernanceTask.FIXED, GovernanceTask.VERIFIED),
                GovernanceTask.CLOSED);
        return move(task, "close", GovernanceTask.CLOSED, null, comment(action), operator);
    }

    @Transactional
    public GovernanceTask ignore(UUID id, TaskAction action, String operator) {
        GovernanceTask task = require(id);
        requireActive(task);
        String reason = comment(action);
        if (isBlank(reason)) {
            throw invalid("comment is required when ignoring a task");
        }
        return move(task, "ignore", GovernanceTask.IGNORED, null, reason, operator);
    }

    @Transactional
    public GovernanceTask reopen(UUID id, TaskAction action, String operator) {
        GovernanceTask task = require(id);
        requireStatus(task, Set.of(GovernanceTask.CLOSED, GovernanceTask.IGNORED),
                GovernanceTask.OPEN);
        return move(task, "reopen", GovernanceTask.OPEN, null, comment(action), operator);
    }

    // ------------------------------------------------------------------

    private GovernanceTask move(GovernanceTask task, String action, String toStatus,
                                String assignee, String comment, String actor) {
        if (taskMapper.transition(task.id(), task.status(), toStatus, assignee, comment) == 0) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Task changed concurrently, please reload: " + task.id());
        }
        taskMapper.addEvent(task.id(), action, task.status(), toStatus, actor, comment);
        return require(task.id());
    }

    private GovernanceTask require(UUID id) {
        return taskMapper.findById(id).orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                "Governance task not found: " + id));
    }

    private static void requireActive(GovernanceTask task) {
        if (!task.active()) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Task is already " + task.status());
        }
    }

    private static void requireStatus(GovernanceTask task, Set<String> allowed,
                                      String target) {
        requireActive(task);
        if (!allowed.contains(task.status())) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Task must be " + allowed + " to become " + target + ", current status is "
                            + task.status());
        }
    }

    private static String defaultPriority(QualityIssueView issue) {
        return issue == null ? "P2" : LEVEL_PRIORITY.getOrDefault(issue.level(), "P2");
    }

    private static String comment(TaskAction action) {
        return action == null ? null : blankToNull(action.comment());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static CmdbException invalid(String message) {
        return new CmdbException(ErrorCode.INVALID_REQUEST, message);
    }
}