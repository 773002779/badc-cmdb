package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.app.CiQualityStats;
import com.acme.cmdb.core.domain.Ci;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Hand-written Spring JDBC repository for {@code ci}.
 *
 * <p>All mutations used by the write path go through this class; the guarded
 * {@link #update(Ci, long)} applies the optimistic-lock version in the
 * {@code WHERE} clause and returns the number of affected rows, so a lost
 * update is detectable (and mapped to {@code CMDB-4120} by the service).</p>
 */
@Repository
public class CiMapper {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> ATTRS = new TypeReference<>() {
    };

    private static final String COLUMNS =
            "id, tenant_id, type_id, name, unique_key, status, env, owner_id, org_unit_id, "
                    + "quality_score, confidence, source, attrs, version, deleted_at, created_at, "
                    + "updated_at, created_by, updated_by";

    private static final RowMapper<Ci> ROW_MAPPER = (rs, rowNum) -> new Ci(
            readUuid(rs, "id"),
            rs.getString("tenant_id"),
            rs.getLong("type_id"),
            rs.getString("name"),
            rs.getString("unique_key"),
            rs.getString("status"),
            rs.getString("env"),
            readLong(rs, "owner_id"),
            readLong(rs, "org_unit_id"),
            readInteger(rs, "quality_score"),
            rs.getBigDecimal("confidence"),
            rs.getString("source"),
            readAttrs(rs.getString("attrs")),
            rs.getLong("version"),
            readInstant(rs, "deleted_at"),
            readInstant(rs, "created_at"),
            readInstant(rs, "updated_at"),
            rs.getString("created_by"),
            rs.getString("updated_by"));

    private final NamedParameterJdbcTemplate jdbc;

    public CiMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Ci> findById(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM ci WHERE id = CAST(:id AS uuid)",
                Map.of("id", id.toString()), ROW_MAPPER).stream().findFirst();
    }

    /**
     * Selects the CI and locks its row with {@code FOR UPDATE} for the rest of
     * the current transaction. Every write path that mutates a CI (values or
     * {@code ci_lock} rows) must use this method so a collector and a manual
     * lock cannot interleave on a stale state (review C1).
     */
    public Optional<Ci> findForUpdate(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM ci "
                        + "WHERE id = CAST(:id AS uuid) FOR UPDATE",
                Map.of("id", id.toString()), ROW_MAPPER).stream().findFirst();
    }

    public Optional<Ci> findByTypeIdAndUniqueKey(long typeId, String uniqueKey) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("typeId", typeId)
                .addValue("uniqueKey", uniqueKey);
        return jdbc.query("SELECT " + COLUMNS + " FROM ci "
                        + "WHERE type_id = :typeId AND unique_key = :uniqueKey "
                        + "AND deleted_at IS NULL",
                params, ROW_MAPPER).stream().findFirst();
    }

    /**
     * Keyset page of active CIs ordered by {@code (updated_at, id)} descending.
     * Every argument is optional; tags are AND-combined. The caller asks for
     * {@code limit + 1} rows to detect {@code has_more}.
     */
    public List<Ci> findPage(List<Long> typeIds, List<String> statuses, String env, Long ownerId,
                             Long orgUnitId, Map<String, String> tags, String ip,
                             String nameLike, Instant updatedSince, Instant cursorUpdatedAt,
                             UUID cursorId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM ci WHERE deleted_at IS NULL");
        MapSqlParameterSource params = new MapSqlParameterSource();
        if (typeIds != null && !typeIds.isEmpty()) {
            sql.append(" AND type_id IN (:typeIds)");
            params.addValue("typeIds", typeIds);
        }
        if (statuses != null && !statuses.isEmpty()) {
            sql.append(" AND status IN (:statuses)");
            params.addValue("statuses", statuses);
        }
        if (env != null) {
            sql.append(" AND env = :env");
            params.addValue("env", env);
        }
        if (ownerId != null) {
            sql.append(" AND owner_id = :ownerId");
            params.addValue("ownerId", ownerId);
        }
        if (orgUnitId != null) {
            sql.append(" AND org_unit_id = :orgUnitId");
            params.addValue("orgUnitId", orgUnitId);
        }
        appendTagFilters(sql, params, tags);
        if (ip != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM jsonb_each_text(ci.attrs) e WHERE e.value = :ip)");
            params.addValue("ip", ip);
        }
        if (nameLike != null) {
            sql.append(" AND ci.name ILIKE :nameLike ESCAPE '\\'");
            params.addValue("nameLike", "%" + escapeLike(nameLike) + "%");
        }
        appendIncrementalAndCursor(sql, params, updatedSince, cursorUpdatedAt, cursorId);
        sql.append(" ORDER BY ci.updated_at DESC, ci.id DESC LIMIT :limit");
        params.addValue("limit", limit);
        return jdbc.query(sql.toString(), params, ROW_MAPPER);
    }

    /** Keyword search over name, unique key, tag values and attribute values. */
    public List<Ci> search(String keyword, Instant cursorUpdatedAt, UUID cursorId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM ci WHERE deleted_at IS NULL");
        MapSqlParameterSource params = new MapSqlParameterSource();
        sql.append(" AND (ci.name ILIKE :keyword ESCAPE '\\'")
                .append(" OR ci.unique_key ILIKE :keyword ESCAPE '\\'")
                .append(" OR EXISTS (SELECT 1 FROM ci_tag t WHERE t.ci_id = ci.id")
                .append(" AND t.value ILIKE :keyword ESCAPE '\\')")
                .append(" OR EXISTS (SELECT 1 FROM jsonb_each_text(ci.attrs) e")
                .append(" WHERE e.value ILIKE :keyword ESCAPE '\\'))");
        params.addValue("keyword", "%" + escapeLike(keyword) + "%");
        appendIncrementalAndCursor(sql, params, null, cursorUpdatedAt, cursorId);
        sql.append(" ORDER BY ci.updated_at DESC, ci.id DESC LIMIT :limit");
        params.addValue("limit", limit);
        return jdbc.query(sql.toString(), params, ROW_MAPPER);
    }

    private static void appendTagFilters(StringBuilder sql, MapSqlParameterSource params,
                                         Map<String, String> tags) {
        if (tags == null) {
            return;
        }
        int index = 0;
        for (Map.Entry<String, String> tag : tags.entrySet()) {
            String alias = "t" + index;
            sql.append(" AND EXISTS (SELECT 1 FROM ci_tag ").append(alias)
                    .append(" WHERE ").append(alias).append(".ci_id = ci.id")
                    .append(" AND ").append(alias).append(".key = :tagKey").append(index)
                    .append(" AND ").append(alias).append(".value = :tagValue").append(index)
                    .append(')');
            params.addValue("tagKey" + index, tag.getKey());
            params.addValue("tagValue" + index, tag.getValue());
            index++;
        }
    }

    private static void appendIncrementalAndCursor(StringBuilder sql, MapSqlParameterSource params,
                                                   Instant updatedSince, Instant cursorUpdatedAt,
                                                   UUID cursorId) {
        if (updatedSince != null) {
            sql.append(" AND ci.updated_at > :updatedSince");
            params.addValue("updatedSince", timestamp(updatedSince));
        }
        if (cursorUpdatedAt != null && cursorId != null) {
            sql.append(" AND (ci.updated_at, ci.id) < (:cursorUpdatedAt, CAST(:cursorId AS uuid))");
            params.addValue("cursorUpdatedAt", timestamp(cursorUpdatedAt));
            params.addValue("cursorId", cursorId.toString());
        }
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * Inserts a CI; a duplicate active {@code (type_id, unique_key)} raises
     * {@link org.springframework.dao.DuplicateKeyException} which the service maps
     * to {@code CMDB-4091}.
     */
    public void insert(Ci ci) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", ci.id().toString())
                .addValue("tenantId", ci.tenantId())
                .addValue("typeId", ci.typeId())
                .addValue("name", ci.name())
                .addValue("uniqueKey", ci.uniqueKey())
                .addValue("status", ci.status())
                .addValue("env", ci.env())
                .addValue("ownerId", ci.ownerId())
                .addValue("orgUnitId", ci.orgUnitId())
                .addValue("qualityScore", ci.qualityScore())
                .addValue("confidence", ci.confidence())
                .addValue("source", ci.source())
                .addValue("attrs", writeJson(ci.attrs()))
                .addValue("version", ci.version())
                .addValue("createdAt", timestamp(ci.createdAt()))
                .addValue("updatedAt", timestamp(ci.updatedAt()))
                .addValue("createdBy", ci.createdBy())
                .addValue("updatedBy", ci.updatedBy());

        jdbc.update("""
                INSERT INTO ci (id, tenant_id, type_id, name, unique_key, status, env, owner_id,
                                org_unit_id, quality_score, confidence, source, attrs, version,
                                created_at, updated_at, created_by, updated_by)
                VALUES (CAST(:id AS uuid), :tenantId, :typeId, :name, :uniqueKey, :status, :env,
                        :ownerId, :orgUnitId, :qualityScore, :confidence, :source,
                        CAST(:attrs AS jsonb), :version, :createdAt, :updatedAt, :createdBy,
                        :updatedBy)
                """, params);
    }

    /**
     * @return number of affected rows; {@code 0} means the version did not match
     *         (or the CI was deleted concurrently)
     */
    public int update(Ci ci, long expectedVersion) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", ci.id().toString())
                .addValue("name", ci.name())
                .addValue("status", ci.status())
                .addValue("env", ci.env())
                .addValue("ownerId", ci.ownerId())
                .addValue("orgUnitId", ci.orgUnitId())
                .addValue("qualityScore", ci.qualityScore())
                .addValue("confidence", ci.confidence())
                .addValue("source", ci.source())
                .addValue("attrs", writeJson(ci.attrs()))
                .addValue("version", ci.version())
                .addValue("updatedAt", timestamp(ci.updatedAt()))
                .addValue("updatedBy", ci.updatedBy())
                .addValue("expectedVersion", expectedVersion);

        return jdbc.update("""
                UPDATE ci
                   SET name         = :name,
                       status       = :status,
                       env          = :env,
                       owner_id     = :ownerId,
                       org_unit_id  = :orgUnitId,
                       quality_score = :qualityScore,
                       confidence   = :confidence,
                       source       = :source,
                       attrs        = CAST(:attrs AS jsonb),
                       version      = :version,
                       updated_at   = :updatedAt,
                       updated_by   = :updatedBy
                 WHERE id = CAST(:id AS uuid)
                   AND version = :expectedVersion
                   AND deleted_at IS NULL
                """, params);
    }

    /**
     * Derived quality score write. It deliberately does not bump the version or
     * emit outbox/history: the score is recomputed metadata owned by the
     * quality engine, not a CI change.
     */
    public int updateQualityScore(UUID id, int score) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", id.toString())
                .addValue("score", score);
        return jdbc.update("""
                UPDATE ci SET quality_score = :score
                 WHERE id = CAST(:id AS uuid) AND deleted_at IS NULL
                   AND (quality_score IS NULL OR quality_score <> :score)
                """, params);
    }

    /** Aggregate quality inputs of all live CIs (dashboard/coverage). */
    public CiQualityStats qualityStats() {
        return jdbc.query("""
                SELECT count(*)                                     AS total,
                       count(quality_score)                         AS scored,
                       coalesce(avg(quality_score), 0)              AS avg_score,
                       count(*) FILTER (WHERE updated_at >= now() - interval '7 days')
                                                                    AS fresh
                  FROM ci WHERE deleted_at IS NULL
                """, rs -> {
            rs.next();
            return new CiQualityStats(rs.getInt("total"), rs.getInt("scored"),
                    rs.getDouble("avg_score"), rs.getInt("fresh"));
        });
    }

    // ------------------------------------------------------------------
    // JDBC helpers (also used by the other core repositories)
    // ------------------------------------------------------------------

    static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    static UUID readUuid(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        if (value == null) {
            return null;
        }
        return value instanceof UUID uuid ? uuid : UUID.fromString(value.toString());
    }

    static Long readLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    static Integer readInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    static Map<String, Object> readAttrs(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return JSON.readValue(json, ATTRS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupted ci.attrs JSON: " + json, e);
        }
    }

    /** Like {@link #readAttrs(String)} but keeps {@code NULL} distinct from {@code {}} (history). */
    static Map<String, Object> readAttrsNullable(String json) {
        return json == null ? null : readAttrs(json);
    }

    static String writeJson(Object value) {
        // Values.toJson converts temporal values (Instant/LocalDate/...) to
        // ISO-8601 strings before Jackson serializes them (review I2), and is
        // the single serializer used by every core mapper.
        return com.acme.cmdb.core.domain.Values.toJson(value);
    }

    }