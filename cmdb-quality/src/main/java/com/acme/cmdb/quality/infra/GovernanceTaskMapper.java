package com.acme.cmdb.quality.infra;

import com.acme.cmdb.quality.app.TaskFilter;
import com.acme.cmdb.quality.app.TaskPage;
import com.acme.cmdb.quality.domain.GovernanceTask;
import com.acme.cmdb.quality.domain.GovernanceTaskEvent;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Repository of {@code governance_task} / {@code governance_task_event}. */
@Repository
public class GovernanceTaskMapper {

    /** Raw counters behind {@link com.acme.cmdb.quality.app.GovernanceMetrics}. */
    public record Counters(int total, int open, int overdue, int closed,
                           double avgResolutionHours, int createdLastWeek,
                           int closedLastWeek) {
    }

    private static final String COLUMNS = """
            id, source_key, issue_id, ci_id,
            (SELECT name FROM ci WHERE ci.id = governance_task.ci_id) AS ci_name,
            title, description, assignee, status, priority, due_at,
            closed_at, comment, created_by, created_at, updated_at
            """;

    private static final RowMapper<GovernanceTask> ROW = (rs, rowNum) -> {
        java.sql.Timestamp dueAt = rs.getTimestamp("due_at");
        String status = rs.getString("status");
        boolean overdue = dueAt != null && dueAt.toInstant().isBefore(java.time.Instant.now())
                && !GovernanceTask.CLOSED.equals(status)
                && !GovernanceTask.IGNORED.equals(status);
        return new GovernanceTask(
                UUID.fromString(rs.getString("id")),
                rs.getString("source_key"),
                rs.getString("issue_id") == null ? null
                        : UUID.fromString(rs.getString("issue_id")),
                rs.getString("ci_id") == null ? null : UUID.fromString(rs.getString("ci_id")),
                rs.getString("ci_name"),
                rs.getString("title"),
                rs.getString("description"),
                rs.getString("assignee"),
                status,
                rs.getString("priority"),
                dueAt == null ? null : dueAt.toInstant(),
                rs.getTimestamp("closed_at") == null ? null
                        : rs.getTimestamp("closed_at").toInstant(),
                rs.getString("comment"),
                rs.getString("created_by"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                overdue);
    };

    private final NamedParameterJdbcTemplate jdbc;

    public GovernanceTaskMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(GovernanceTask task) {
        jdbc.update(INSERT_SQL, params(task));
    }

    /**
     * Insert unless an open task for the same issue already exists.
     *
     * @return false when the loss-free {@code uq_task_issue_open} guard skipped
     *         the insert (concurrent convert / repeated quality run)
     */
    public boolean insertIfAbsent(GovernanceTask task) {
        return jdbc.update(INSERT_SQL + """
                ON CONFLICT DO NOTHING
                """, params(task)) > 0;
    }

    private static final String INSERT_SQL = """
            INSERT INTO governance_task (id, source_key, issue_id, ci_id, title, description,
                                         assignee, status, priority, due_at, closed_at, comment,
                                         created_by, created_at, updated_at)
            VALUES (CAST(:id AS uuid), :sourceKey, CAST(:issueId AS uuid), CAST(:ciId AS uuid),
                    :title, :description, :assignee, :status, :priority, :dueAt, :closedAt,
                    :comment, :createdBy, :createdAt, :updatedAt)
            """;

    private static MapSqlParameterSource params(GovernanceTask task) {
        return new MapSqlParameterSource()
                .addValue("id", task.id().toString())
                .addValue("sourceKey", task.sourceKey())
                .addValue("issueId", task.issueId() == null ? null : task.issueId().toString())
                .addValue("ciId", task.ciId() == null ? null : task.ciId().toString())
                .addValue("title", task.title())
                .addValue("description", task.description())
                .addValue("assignee", task.assignee())
                .addValue("status", task.status())
                .addValue("priority", task.priority())
                .addValue("dueAt", timestamp(task.dueAt()))
                .addValue("closedAt", timestamp(task.closedAt()))
                .addValue("comment", task.comment())
                .addValue("createdBy", task.createdBy())
                .addValue("createdAt", timestamp(task.createdAt()))
                .addValue("updatedAt", timestamp(task.updatedAt()));
    }

    public Optional<GovernanceTask> findById(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM governance_task WHERE id = CAST(:id AS uuid)",
                Map.of("id", id.toString()), ROW).stream().findFirst();
    }

    public Optional<GovernanceTask> findOpenByIssue(UUID issueId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM governance_task "
                        + "WHERE issue_id = CAST(:issueId AS uuid) "
                        + "AND status NOT IN ('closed', 'ignored') ORDER BY created_at LIMIT 1",
                Map.of("issueId", issueId.toString()), ROW).stream().findFirst();
    }

    public TaskPage find(TaskFilter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", filter.limit())
                .addValue("offset", filter.offset());
        String where = where(filter, params);
        List<GovernanceTask> items = jdbc.query("SELECT " + COLUMNS + " FROM governance_task"
                + where + " ORDER BY CASE status"
                + " WHEN 'open' THEN 0 WHEN 'assigned' THEN 1 WHEN 'fixed' THEN 2"
                + " WHEN 'verified' THEN 3 WHEN 'closed' THEN 4 ELSE 5 END,"
                + " due_at NULLS LAST, created_at DESC LIMIT :limit OFFSET :offset",
                params, ROW);
        Integer total = jdbc.queryForObject("SELECT count(*) FROM governance_task" + where,
                params, Integer.class);
        return new TaskPage(items, total == null ? 0 : total, filter.limit(), filter.offset());
    }

    /** Status-guarded transition; 0 means the task moved concurrently. */
    public int transition(UUID id, String fromStatus, String toStatus, String assignee,
                          String comment) {
        return jdbc.update("""
                UPDATE governance_task
                   SET status = :toStatus,
                       assignee = COALESCE(:assignee, assignee),
                       comment = COALESCE(:comment, comment),
                       closed_at = CASE WHEN :toStatus = 'closed' THEN now() ELSE closed_at END,
                       updated_at = now()
                 WHERE id = CAST(:id AS uuid) AND status = :fromStatus
                """, new MapSqlParameterSource()
                .addValue("id", id.toString())
                .addValue("fromStatus", fromStatus)
                .addValue("toStatus", toStatus)
                .addValue("assignee", assignee)
                .addValue("comment", comment));
    }

    public void addEvent(UUID taskId, String action, String fromStatus, String toStatus,
                         String actor, String comment) {
        jdbc.update("""
                INSERT INTO governance_task_event (task_id, action, from_status, to_status,
                                                   actor, comment)
                VALUES (CAST(:taskId AS uuid), :action, :fromStatus, :toStatus, :actor, :comment)
                """, new MapSqlParameterSource()
                .addValue("taskId", taskId.toString())
                .addValue("action", action)
                .addValue("fromStatus", fromStatus)
                .addValue("toStatus", toStatus)
                .addValue("actor", actor)
                .addValue("comment", comment));
    }

    public List<GovernanceTaskEvent> events(UUID taskId) {
        return jdbc.query("""
                SELECT id, task_id, action, from_status, to_status, actor, comment, created_at
                  FROM governance_task_event WHERE task_id = CAST(:taskId AS uuid)
                 ORDER BY id
                """, Map.of("taskId", taskId.toString()), (rs, rowNum) ->
                new GovernanceTaskEvent(rs.getLong("id"), UUID.fromString(rs.getString("task_id")),
                        rs.getString("action"), rs.getString("from_status"),
                        rs.getString("to_status"), rs.getString("actor"),
                        rs.getString("comment"), rs.getTimestamp("created_at").toInstant()));
    }

    public Counters counters() {
        return jdbc.query("""
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE status NOT IN ('closed', 'ignored')) AS open,
                       count(*) FILTER (WHERE status NOT IN ('closed', 'ignored')
                                           AND due_at IS NOT NULL AND due_at < now()) AS overdue,
                       count(*) FILTER (WHERE status = 'closed') AS closed,
                       coalesce(avg(EXTRACT(EPOCH FROM (closed_at - created_at)) / 3600.0)
                                FILTER (WHERE closed_at IS NOT NULL), 0) AS avg_hours,
                       count(*) FILTER (WHERE created_at >= now() - interval '7 days') AS created_7d,
                       count(*) FILTER (WHERE closed_at >= now() - interval '7 days') AS closed_7d
                  FROM governance_task
                """, rs -> {
            rs.next();
            return new Counters(rs.getInt("total"), rs.getInt("open"), rs.getInt("overdue"),
                    rs.getInt("closed"), rs.getDouble("avg_hours"), rs.getInt("created_7d"),
                    rs.getInt("closed_7d"));
        });
    }

    public Map<String, Integer> countsByStatus() {
        return jdbc.query("SELECT status, count(*) AS c FROM governance_task GROUP BY status",
                rs -> {
                    Map<String, Integer> counts = new LinkedHashMap<>();
                    while (rs.next()) {
                        counts.put(rs.getString("status"), rs.getInt("c"));
                    }
                    return counts;
                });
    }

    public Map<String, Integer> activeCountsByPriority() {
        return jdbc.query("""
                SELECT priority, count(*) AS c FROM governance_task
                 WHERE status NOT IN ('closed', 'ignored') GROUP BY priority
                 ORDER BY priority
                """, rs -> {
            Map<String, Integer> counts = new LinkedHashMap<>();
            while (rs.next()) {
                counts.put(rs.getString("priority"), rs.getInt("c"));
            }
            return counts;
        });
    }

    private static String where(TaskFilter filter, MapSqlParameterSource params) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (filter.status() != null) {
            where.append(" AND status = :status");
            params.addValue("status", filter.status());
        }
        if (filter.assignee() != null) {
            where.append(" AND assignee = :assignee");
            params.addValue("assignee", filter.assignee());
        }
        if (filter.priority() != null) {
            where.append(" AND priority = :priority");
            params.addValue("priority", filter.priority());
        }
        if (filter.ciId() != null) {
            where.append(" AND ci_id = CAST(:ciId AS uuid)");
            params.addValue("ciId", filter.ciId().toString());
        }
        if (Boolean.TRUE.equals(filter.overdue())) {
            where.append(" AND status NOT IN ('closed', 'ignored')")
                    .append(" AND due_at IS NOT NULL AND due_at < now()");
        }
        return where.toString();
    }

    private static java.sql.Timestamp timestamp(java.time.Instant instant) {
        return instant == null ? null : java.sql.Timestamp.from(instant);
    }
}