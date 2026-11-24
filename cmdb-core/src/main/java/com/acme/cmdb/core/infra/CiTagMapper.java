package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.domain.CiTag;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Repository for {@code ci_tag}. */
@Repository
public class CiTagMapper {

    private final NamedParameterJdbcTemplate jdbc;

    public CiTagMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, String> findByCi(UUID ciId) {
        Map<String, String> tags = new LinkedHashMap<>();
        jdbc.query("SELECT key, value FROM ci_tag WHERE ci_id = CAST(:ciId AS uuid) ORDER BY key",
                Map.of("ciId", ciId.toString()),
                rs -> {
                    tags.put(rs.getString("key"), rs.getString("value"));
                });
        return tags;
    }

    /** Tags of several CIs in one round trip; CIs without tags are absent from the result. */
    public Map<UUID, Map<String, String>> findByCiIds(Collection<UUID> ciIds) {
        Map<UUID, Map<String, String>> byCi = new LinkedHashMap<>();
        if (ciIds == null || ciIds.isEmpty()) {
            return byCi;
        }
        jdbc.query("SELECT ci_id, key, value FROM ci_tag WHERE ci_id IN (:ciIds) ORDER BY ci_id, key",
                Map.of("ciIds", ciIds),
                rs -> {
                    UUID ciId = rs.getObject("ci_id", UUID.class);
                    byCi.computeIfAbsent(ciId, ignored -> new LinkedHashMap<>())
                            .put(rs.getString("key"), rs.getString("value"));
                });
        return byCi;
    }

    public void upsert(CiTag tag) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciId", tag.ciId().toString())
                .addValue("key", tag.key())
                .addValue("value", tag.value());
        jdbc.update("""
                INSERT INTO ci_tag (ci_id, key, value)
                VALUES (CAST(:ciId AS uuid), :key, :value)
                ON CONFLICT (ci_id, key) DO UPDATE SET value = EXCLUDED.value
                """, params);
    }

    public void delete(UUID ciId, String key) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciId", ciId.toString())
                .addValue("key", key);
        jdbc.update("DELETE FROM ci_tag WHERE ci_id = CAST(:ciId AS uuid) AND key = :key", params);
    }

    public int countByCi(UUID ciId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM ci_tag WHERE ci_id = CAST(:ciId AS uuid)",
                Map.of("ciId", ciId.toString()), Integer.class);
        return count == null ? 0 : count;
    }
}