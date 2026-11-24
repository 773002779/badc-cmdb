package com.acme.cmdb.discovery.infra;

import com.acme.cmdb.discovery.domain.CollectRun;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/** Repository for {@code collect_run}. */
@Repository
public class CollectRunMapper {

    private static final String COLUMNS =
            "id, task_id, trigger_type, started_at, finished_at, status, stats, error";

    private static final RowMapper<CollectRun> ROW_MAPPER = (rs, rowNum) -> new CollectRun(
            rs.getLong("id"),
            rs.getLong("task_id"),
            rs.getString("trigger_type"),
            DiscoveryJson.instant(rs, "started_at"),
            DiscoveryJson.instant(rs, "finished_at"),
            rs.getString("status"),
            DiscoveryJson.readMap(rs.getString("stats")),
            rs.getString("error"));

    private final NamedParameterJdbcTemplate jdbc;

    public CollectRunMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long start(long taskId, String triggerType, Instant startedAt) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("taskId", taskId)
                .addValue("triggerType", triggerType == null ? "schedule" : triggerType)
                .addValue("startedAt", DiscoveryJson.timestamp(startedAt))
                .addValue("status", CollectRun.RUNNING);
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO collect_run (task_id, trigger_type, started_at, status)
                VALUES (:taskId, :triggerType, :startedAt, :status)
                """, params, keyHolder, new String[]{"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("collect_run insert did not return an id");
        }
        return key.longValue();
    }

    public void finish(long id, String status, Map<String, Object> stats, String error,
                       Instant finishedAt) {
        jdbc.update("""
                        UPDATE collect_run
                           SET status = :status,
                               stats = CAST(:stats AS jsonb),
                               error = :error,
                               finished_at = :finishedAt
                         WHERE id = :id
                        """,
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("status", status)
                        .addValue("stats", DiscoveryJson.write(stats))
                        .addValue("error", error)
                        .addValue("finishedAt", DiscoveryJson.timestamp(finishedAt)));
    }

    public Optional<CollectRun> findById(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_run WHERE id = :id",
                Map.of("id", id), ROW_MAPPER).stream().findFirst();
    }

    public int countByTask(long taskId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM collect_run WHERE task_id = :taskId",
                Map.of("taskId", taskId), Integer.class);
        return count == null ? 0 : count;
    }

    public java.util.List<CollectRun> findByTask(long taskId, int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_run WHERE task_id = :taskId "
                        + "ORDER BY started_at DESC LIMIT :limit",
                new MapSqlParameterSource().addValue("taskId", taskId)
                        .addValue("limit", Math.max(1, Math.min(limit, 200))), ROW_MAPPER);
    }

    public java.util.List<CollectRun> findRecent(int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_run "
                        + "ORDER BY started_at DESC LIMIT :limit",
                new MapSqlParameterSource().addValue("limit",
                        Math.max(1, Math.min(limit, 200))), ROW_MAPPER);
    }
}