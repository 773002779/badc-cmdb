package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.app.InventoryHost;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/** Read-only queries behind {@code GET /inventory/ansible}. */
@Repository
public class InventoryMapper {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> ATTRS = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, String>> TAGS = new TypeReference<>() {
    };

    private static final RowMapper<InventoryHost> ROW_MAPPER = (rs, rowNum) -> new InventoryHost(
            rs.getObject("id", java.util.UUID.class),
            rs.getString("type_code"),
            rs.getString("name"),
            rs.getString("status"),
            rs.getString("env"),
            rs.getObject("owner_id", Long.class),
            rs.getObject("org_unit_id", Long.class),
            rs.getString("ip"),
            read(rs.getString("attrs_json"), ATTRS),
            read(rs.getString("tags_json"), TAGS));

    private final NamedParameterJdbcTemplate jdbc;

    public InventoryMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<InventoryHost> findHosts(String env, String tagKey, String tagValue, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("env", env)
                .addValue("tagKey", tagKey)
                .addValue("tagValue", tagValue)
                .addValue("limit", limit + 1);
        return jdbc.query("""
                SELECT c.id, t.code AS type_code, c.name, c.status, c.env, c.owner_id,
                       c.org_unit_id,
                       COALESCE(c.attrs ->> 'private_ip', c.attrs ->> 'public_ip',
                                c.attrs ->> 'ip', c.attrs ->> 'node_ip') AS ip,
                       CAST(c.attrs AS text) AS attrs_json,
                       CAST(COALESCE((SELECT jsonb_object_agg(tag.key, tag.value)
                                        FROM ci_tag tag WHERE tag.ci_id = c.id),
                                     '{}'::jsonb) AS text) AS tags_json
                  FROM ci c
                  JOIN ci_type t ON t.id = c.type_id
                 WHERE c.deleted_at IS NULL
                   AND t.code IN ('cloud_host', 'bare_metal', 'k8s_node', 'host')
                   AND (CAST(:env AS text) IS NULL OR c.env = :env)
                   AND (CAST(:tagKey AS text) IS NULL OR EXISTS (
                         SELECT 1 FROM ci_tag tag
                          WHERE tag.ci_id = c.id AND tag.key = :tagKey
                            AND tag.value = :tagValue))
                 ORDER BY c.name, c.id
                 LIMIT :limit
                """, params, ROW_MAPPER);
    }

    private static <T> T read(String json, TypeReference<T> type) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("Invalid JSON in inventory row", e);
        }
    }
}