package com.acme.cmdb.quality.infra;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Repository of {@code quality_run}. */
@Repository
public class QualityRunMapper {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RunView(long id, Instant startedAt, Instant finishedAt, String triggerSource,
                          String scope, int rules, int evaluated, int opened, int resolved,
                          String status, String error) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public QualityRunMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long start(String trigger, String scope) {
        Long id = jdbc.queryForObject("""
                INSERT INTO quality_run (trigger_source, scope, status)
                VALUES (:trigger, :scope, 'running') RETURNING id
                """, new MapSqlParameterSource()
                .addValue("trigger", trigger)
                .addValue("scope", scope), Long.class);
        return id == null ? 0 : id;
    }

    public void finish(long id, int rules, int evaluated, int opened, int resolved,
                       String status, String error) {
        jdbc.update("""
                UPDATE quality_run
                   SET finished_at = now(), rules = :rules, evaluated = :evaluated,
                       issues_opened = :opened, issues_resolved = :resolved,
                       status = :status, error = :error
                 WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("rules", rules)
                .addValue("evaluated", evaluated)
                .addValue("opened", opened)
                .addValue("resolved", resolved)
                .addValue("status", status)
                .addValue("error", error));
    }

    public List<RunView> recent(int limit) {
        return jdbc.query("""
                SELECT id, started_at, finished_at, trigger_source, scope, rules, evaluated,
                       issues_opened, issues_resolved, status, error
                  FROM quality_run ORDER BY id DESC LIMIT :limit
                """, Map.of("limit", Math.max(1, limit)), (rs, rowNum) -> new RunView(
                rs.getLong("id"),
                rs.getTimestamp("started_at").toInstant(),
                rs.getTimestamp("finished_at") == null ? null
                        : rs.getTimestamp("finished_at").toInstant(),
                rs.getString("trigger_source"),
                rs.getString("scope"),
                rs.getInt("rules"),
                rs.getInt("evaluated"),
                rs.getInt("issues_opened"),
                rs.getInt("issues_resolved"),
                rs.getString("status"),
                rs.getString("error")));
    }
}
