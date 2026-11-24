package com.acme.cmdb.discovery.infra;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.Optional;

/** Repository for {@code collect_cursor} (one cursor per task/region/type). */
@Repository
public class CollectCursorMapper {

    private final NamedParameterJdbcTemplate jdbc;

    public CollectCursorMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<String> find(long taskId, String region, String resourceType) {
        return jdbc.query("SELECT cursor FROM collect_cursor "
                        + "WHERE task_id = :taskId AND region = :region "
                        + "AND resource_type = :resourceType",
                new MapSqlParameterSource()
                        .addValue("taskId", taskId)
                        .addValue("region", region)
                        .addValue("resourceType", resourceType),
                (rs, rowNum) -> rs.getString("cursor")).stream().findFirst();
    }

    public void upsert(long taskId, String region, String resourceType, String cursor) {
        jdbc.update("""
                        INSERT INTO collect_cursor (task_id, region, resource_type, cursor, updated_at)
                        VALUES (:taskId, :region, :resourceType, :cursor, now())
                        ON CONFLICT (task_id, region, resource_type)
                        DO UPDATE SET cursor = EXCLUDED.cursor, updated_at = now()
                        """,
                new MapSqlParameterSource()
                        .addValue("taskId", taskId)
                        .addValue("region", region)
                        .addValue("resourceType", resourceType)
                        .addValue("cursor", cursor));
    }

    public int countByTask(long taskId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM collect_cursor WHERE task_id = :taskId",
                Map.of("taskId", taskId), Integer.class);
        return count == null ? 0 : count;
    }
}