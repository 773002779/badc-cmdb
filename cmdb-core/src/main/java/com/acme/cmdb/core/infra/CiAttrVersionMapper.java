package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.domain.CiAttrVersion;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Repository for {@code ci_attr_version} (attribute-level history and provenance). */
@Repository
public class CiAttrVersionMapper {

    private static final String COLUMNS =
            "id, ci_id, attr_code, value, source, confidence, applied, changed_by, changed_at, "
                    + "request_id";

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final RowMapper<CiAttrVersion> ROW_MAPPER = (rs, rowNum) -> new CiAttrVersion(
            rs.getLong("id"),
            CiMapper.readUuid(rs, "ci_id"),
            rs.getString("attr_code"),
            readValue(rs.getString("value")),
            rs.getString("source"),
            rs.getBigDecimal("confidence"),
            rs.getBoolean("applied"),
            rs.getString("changed_by"),
            CiMapper.readInstant(rs, "changed_at"),
            rs.getString("request_id"));

    private final NamedParameterJdbcTemplate jdbc;

    public CiAttrVersionMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(CiAttrVersion version) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciId", version.ciId().toString())
                .addValue("attrCode", version.attrCode())
                .addValue("value", CiMapper.writeJson(version.value()))
                .addValue("source", version.source())
                .addValue("confidence", version.confidence())
                .addValue("applied", version.applied())
                .addValue("changedBy", version.changedBy())
                .addValue("changedAt", CiMapper.timestamp(version.changedAt()))
                .addValue("requestId", version.requestId());

        jdbc.update("""
                INSERT INTO ci_attr_version (ci_id, attr_code, value, source, confidence, applied,
                                             changed_by, changed_at, request_id)
                VALUES (CAST(:ciId AS uuid), :attrCode, CAST(:value AS jsonb), :source,
                        :confidence, :applied, :changedBy, :changedAt, :requestId)
                """, params);
    }

    /**
     * Latest <em>applied</em> row per attribute code: the provenance used as the
     * "currently stored" candidate by the authority resolution. Non-applied
     * observations must never become the baseline (review N2).
     */
    public Map<String, CiAttrVersion> findLatestByCi(UUID ciId) {
        List<CiAttrVersion> rows = jdbc.query("""
                SELECT DISTINCT ON (attr_code) """ + COLUMNS + """
                  FROM ci_attr_version
                 WHERE ci_id = CAST(:ciId AS uuid) AND applied = TRUE
                 ORDER BY attr_code, changed_at DESC, id DESC
                """, Map.of("ciId", ciId.toString()), ROW_MAPPER);
        Map<String, CiAttrVersion> byCode = new java.util.LinkedHashMap<>();
        for (CiAttrVersion row : rows) {
            byCode.put(row.attrCode(), row);
        }
        return byCode;
    }

    /** Every row, including the non-applied observations (marked by {@code applied=false}). */
    public List<CiAttrVersion> findByCi(UUID ciId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM ci_attr_version "
                        + "WHERE ci_id = CAST(:ciId AS uuid) ORDER BY id",
                Map.of("ciId", ciId.toString()), ROW_MAPPER);
    }

    public int countByCi(UUID ciId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM ci_attr_version WHERE ci_id = CAST(:ciId AS uuid)",
                Map.of("ciId", ciId.toString()), Integer.class);
        return count == null ? 0 : count;
    }

    public int countByCiAndAttr(UUID ciId, String attrCode) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciId", ciId.toString())
                .addValue("attrCode", attrCode);
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM ci_attr_version "
                        + "WHERE ci_id = CAST(:ciId AS uuid) AND attr_code = :attrCode",
                params, Integer.class);
        return count == null ? 0 : count;
    }

    public int countAppliedByCiAndAttr(UUID ciId, String attrCode) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciId", ciId.toString())
                .addValue("attrCode", attrCode);
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM ci_attr_version WHERE ci_id = CAST(:ciId AS uuid) "
                        + "AND attr_code = :attrCode AND applied = TRUE",
                params, Integer.class);
        return count == null ? 0 : count;
    }

    private static Object readValue(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, Object.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupted ci_attr_version.value JSON: " + json, e);
        }
    }
}