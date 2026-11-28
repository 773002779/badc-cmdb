package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.ReconcileConflict;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Repository for {@code reconcile_conflict}.
 *
 * <p>The table belongs to the quality domain in the database design but is
 * created by {@code V3__ci.sql} because the write path needs it from day one
 * (ruling T3-schema).</p>
 */
@Repository
public class ReconcileConflictMapper {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<Map<String, Object>>> CANDIDATES = new TypeReference<>() {
    };

    private static final String COLUMNS =
            "id, ci_id, attr_code, candidates, status, resolution, resolved_by, resolved_at, "
                    + "created_at";

    private static final RowMapper<ReconcileConflict> ROW_MAPPER = (rs, rowNum) -> new ReconcileConflict(
            CiMapper.readUuid(rs, "id"),
            CiMapper.readUuid(rs, "ci_id"),
            rs.getString("attr_code"),
            readCandidates(rs.getString("candidates")),
            rs.getString("status"),
            CiMapper.readAttrs(rs.getString("resolution")),
            rs.getString("resolved_by"),
            CiMapper.readInstant(rs, "resolved_at"),
            CiMapper.readInstant(rs, "created_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public ReconcileConflictMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(ReconcileConflict conflict) {
        List<Map<String, Object>> candidates = new ArrayList<>(conflict.candidates().size());
        for (Candidate candidate : conflict.candidates()) {
            candidates.add(candidate.toJson());
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", conflict.id().toString())
                .addValue("ciId", conflict.ciId().toString())
                .addValue("attrCode", conflict.attrCode())
                .addValue("candidates", writeJson(candidates))
                .addValue("status", conflict.status())
                .addValue("resolution", CiMapper.writeJson(conflict.resolution()))
                .addValue("resolvedBy", conflict.resolvedBy())
                .addValue("resolvedAt", CiMapper.timestamp(conflict.resolvedAt()))
                .addValue("createdAt", CiMapper.timestamp(conflict.createdAt()));

        jdbc.update("""
                INSERT INTO reconcile_conflict (id, ci_id, attr_code, candidates, status,
                                                resolution, resolved_by, resolved_at, created_at)
                VALUES (CAST(:id AS uuid), CAST(:ciId AS uuid), :attrCode,
                        CAST(:candidates AS jsonb), :status, CAST(:resolution AS jsonb),
                        :resolvedBy, :resolvedAt, :createdAt)
                """, params);
    }

    public List<ReconcileConflict> findByCi(UUID ciId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM reconcile_conflict "
                        + "WHERE ci_id = CAST(:ciId AS uuid) ORDER BY created_at, id",
                Map.of("ciId", ciId.toString()), ROW_MAPPER);
    }

    public List<ReconcileConflict> findOpenByCi(UUID ciId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM reconcile_conflict "
                        + "WHERE ci_id = CAST(:ciId AS uuid) AND status = 'open' "
                        + "ORDER BY created_at, id",
                Map.of("ciId", ciId.toString()), ROW_MAPPER);
    }

    public int countByCiAndStatus(UUID ciId, String status) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciId", ciId.toString())
                .addValue("status", status);
        Integer count = jdbc.queryForObject("SELECT count(*) FROM reconcile_conflict "
                + "WHERE ci_id = CAST(:ciId AS uuid) AND status = :status", params, Integer.class);
        return count == null ? 0 : count;
    }

    /** Open conflicts grouped by CI for one quality-engine pass. */
    public Map<UUID, Integer> openCounts() {
        return jdbc.query("""
                SELECT ci_id, count(*) AS open_count
                  FROM reconcile_conflict WHERE status = 'open'
                 GROUP BY ci_id
                """, rs -> {
            Map<UUID, Integer> counts = new java.util.HashMap<>();
            while (rs.next()) {
                counts.put(CiMapper.readUuid(rs, "ci_id"), rs.getInt("open_count"));
            }
            return counts;
        });
    }

    // ------------------------------------------------------------------
    // Conflict console (M2-3 arbitration)
    // ------------------------------------------------------------------

    public Optional<ReconcileConflict> findById(UUID id) {
        List<ReconcileConflict> rows = jdbc.query("SELECT " + COLUMNS
                        + " FROM reconcile_conflict WHERE id = CAST(:id AS uuid)",
                Map.of("id", id.toString()), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public List<ReconcileConflict> findPage(String status, UUID ciId, int limit, int offset) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", limit)
                .addValue("offset", offset);
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        appendFilters(where, params, status, ciId);
        return jdbc.query("SELECT " + COLUMNS + " FROM reconcile_conflict" + where
                + " ORDER BY created_at, id LIMIT :limit OFFSET :offset", params, ROW_MAPPER);
    }

    public int count(String status, UUID ciId) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        appendFilters(where, params, status, ciId);
        Integer count = jdbc.queryForObject("SELECT count(*) FROM reconcile_conflict" + where,
                params, Integer.class);
        return count == null ? 0 : count;
    }

    /** Marks one open conflict resolved; 0 means it was already handled. */
    public int resolve(UUID id, String status, Map<String, Object> resolution, String operator) {
        return jdbc.update("""
                UPDATE reconcile_conflict
                   SET status = :status, resolution = CAST(:resolution AS jsonb),
                       resolved_by = :operator, resolved_at = now()
                 WHERE id = CAST(:id AS uuid) AND status = 'open'
                """, new MapSqlParameterSource()
                .addValue("id", id.toString())
                .addValue("status", status)
                .addValue("resolution", CiMapper.writeJson(resolution))
                .addValue("operator", operator));
    }

    /**
     * The same CI/attribute usually accumulates several open rows (one per
     * reconciliation round). A manual decision supersedes all of them.
     */
    public int resolveSiblings(UUID ciId, String attrCode, UUID exceptId, String status,
                               Map<String, Object> resolution, String operator) {
        return jdbc.update("""
                UPDATE reconcile_conflict
                   SET status = :status, resolution = CAST(:resolution AS jsonb),
                       resolved_by = :operator, resolved_at = now()
                 WHERE ci_id = CAST(:ciId AS uuid) AND attr_code = :attrCode
                   AND id <> CAST(:exceptId AS uuid) AND status = 'open'
                """, new MapSqlParameterSource()
                .addValue("ciId", ciId.toString())
                .addValue("attrCode", attrCode)
                .addValue("exceptId", exceptId.toString())
                .addValue("status", status)
                .addValue("resolution", CiMapper.writeJson(resolution))
                .addValue("operator", operator));
    }

    public Map<String, Integer> countsByStatus() {
        return jdbc.query("""
                SELECT status, count(*) AS c FROM reconcile_conflict GROUP BY status
                """, rs -> {
            Map<String, Integer> counts = new java.util.LinkedHashMap<>();
            while (rs.next()) {
                counts.put(rs.getString("status"), rs.getInt("c"));
            }
            return counts;
        });
    }

    private static void appendFilters(StringBuilder where, MapSqlParameterSource params,
                                      String status, UUID ciId) {
        if (status != null && !status.isBlank()) {
            where.append(" AND status = :status");
            params.addValue("status", status.trim());
        }
        if (ciId != null) {
            where.append(" AND ci_id = CAST(:ciId AS uuid)");
            params.addValue("ciId", ciId.toString());
        }
    }

    private static List<Candidate> readCandidates(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> raw = JSON.readValue(json, CANDIDATES);
            List<Candidate> candidates = new ArrayList<>(raw.size());
            for (Map<String, Object> entry : raw) {
                Object confidence = entry.get("confidence");
                candidates.add(new Candidate(
                        (String) entry.get("source"),
                        entry.get("value"),
                        confidence == null ? null
                                : confidence instanceof BigDecimal decimal ? decimal
                                : new BigDecimal(confidence.toString()),
                        entry.get("at") == null ? null : Instant.parse(entry.get("at").toString())));
            }
            return candidates;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupted reconcile_conflict.candidates JSON: " + json,
                    e);
        }
    }

    private static String writeJson(Object value) {
        return com.acme.cmdb.core.domain.Values.toJson(value);
    }
}