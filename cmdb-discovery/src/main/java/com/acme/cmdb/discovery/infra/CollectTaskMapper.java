package com.acme.cmdb.discovery.infra;

import com.acme.cmdb.discovery.domain.CollectTask;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Repository for {@code collect_task}. */
@Repository
public class CollectTaskMapper {

    private static final String COLUMNS =
            "id, account_id, resource_type, mode, cron_expr, enabled, config, last_run_at, "
                    + "next_run_at, created_at";

    private static final RowMapper<CollectTask> ROW_MAPPER = (rs, rowNum) -> new CollectTask(
            rs.getLong("id"),
            rs.getLong("account_id"),
            rs.getString("resource_type"),
            rs.getString("mode"),
            rs.getString("cron_expr"),
            rs.getBoolean("enabled"),
            DiscoveryJson.readMap(rs.getString("config")),
            DiscoveryJson.instant(rs, "last_run_at"),
            DiscoveryJson.instant(rs, "next_run_at"),
            DiscoveryJson.instant(rs, "created_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public CollectTaskMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(CollectTask task) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("accountId", task.accountId())
                .addValue("resourceType", task.resourceType())
                .addValue("mode", task.mode())
                .addValue("cronExpr", task.cronExpr())
                .addValue("enabled", task.enabled())
                .addValue("config", DiscoveryJson.write(task.config()))
                .addValue("nextRunAt", DiscoveryJson.timestamp(
                        task.nextRunAt() == null ? Instant.now() : task.nextRunAt()));
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO collect_task (account_id, resource_type, mode, cron_expr, enabled,
                                          config, next_run_at)
                VALUES (:accountId, :resourceType, :mode, :cronExpr, :enabled,
                        CAST(:config AS jsonb), :nextRunAt)
                """, params, keyHolder, new String[]{"id"});
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("collect_task insert did not return an id");
        }
        return key.longValue();
    }

    public Optional<CollectTask> findById(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_task WHERE id = :id",
                Map.of("id", id), ROW_MAPPER).stream().findFirst();
    }

    public List<CollectTask> findDue(Instant now, int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_task "
                        + "WHERE enabled = TRUE AND (next_run_at IS NULL OR next_run_at <= :now) "
                        + "ORDER BY next_run_at NULLS FIRST LIMIT :limit",
                new MapSqlParameterSource().addValue("now", DiscoveryJson.timestamp(now))
                        .addValue("limit", limit), ROW_MAPPER);
    }

    public List<CollectTask> findByAccount(long accountId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_task WHERE account_id = :accountId "
                + "ORDER BY id", Map.of("accountId", accountId), ROW_MAPPER);
    }

    public List<CollectTask> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_task ORDER BY id", ROW_MAPPER);
    }

    public int countByAccount(long accountId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM collect_task WHERE account_id = :accountId",
                Map.of("accountId", accountId), Integer.class);
        return count == null ? 0 : count;
    }

    public void update(long id, String mode, String cronExpr, boolean enabled,
                       Map<String, Object> config) {
        jdbc.update("""
                UPDATE collect_task SET mode = :mode, cron_expr = :cronExpr, enabled = :enabled,
                                        config = CAST(:config AS jsonb)
                 WHERE id = :id
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("mode", mode)
                .addValue("cronExpr", cronExpr)
                .addValue("enabled", enabled)
                .addValue("config", DiscoveryJson.write(config)));
    }

    public void setEnabled(long id, boolean enabled) {
        jdbc.update("UPDATE collect_task SET enabled = :enabled WHERE id = :id",
                Map.of("id", id, "enabled", enabled));
    }

    public void delete(long id) {
        jdbc.update("DELETE FROM collect_task WHERE id = :id", Map.of("id", id));
    }

    public void updateAfterRun(long id, Instant lastRunAt, Instant nextRunAt) {
        jdbc.update("UPDATE collect_task SET last_run_at = :lastRunAt, next_run_at = :nextRunAt "
                        + "WHERE id = :id",
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("lastRunAt", DiscoveryJson.timestamp(lastRunAt))
                        .addValue("nextRunAt", DiscoveryJson.timestamp(nextRunAt)));
    }
}