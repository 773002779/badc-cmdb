package com.acme.cmdb.model.infra;

import com.acme.cmdb.model.domain.CiType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Hand-written Spring JDBC repository for {@code ci_type}. Kept intentionally
 * thin: SQL lives here, all invariants live in
 * {@link com.acme.cmdb.model.app.ModelService}.
 */
@Repository
public class CiTypeMapper {

    private static final String COLUMNS =
            "id, code, name, parent_id, level, enabled, schema_version, icon, description";

    private static final RowMapper<CiType> ROW_MAPPER = (rs, rowNum) -> {
        long parentId = rs.getLong("parent_id");
        Long nullableParentId = rs.wasNull() ? null : parentId;
        return new CiType(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                nullableParentId,
                rs.getInt("level"),
                rs.getBoolean("enabled"),
                rs.getInt("schema_version"),
                rs.getString("icon"),
                rs.getString("description"));
    };

    private final NamedParameterJdbcTemplate jdbc;

    public CiTypeMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(CiType type) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("code", type.code())
                .addValue("name", type.name())
                .addValue("parentId", type.parentId())
                .addValue("level", type.level())
                .addValue("enabled", type.enabled())
                .addValue("schemaVersion", type.schemaVersion())
                .addValue("icon", type.icon())
                .addValue("description", type.description());

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO ci_type (code, name, parent_id, level, enabled, schema_version, icon, description)
                VALUES (:code, :name, :parentId, :level, :enabled, :schemaVersion, :icon, :description)
                """, params, keyHolder, new String[]{"id"});

        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("ci_type insert did not return a generated id");
        }
        return key.longValue();
    }

    public Optional<CiType> findById(long id) {
        List<CiType> rows = jdbc.query("SELECT " + COLUMNS + " FROM ci_type WHERE id = :id",
                Map.of("id", id), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public Optional<CiType> findByCode(String code) {
        List<CiType> rows = jdbc.query("SELECT " + COLUMNS + " FROM ci_type WHERE code = :code",
                Map.of("code", code), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public List<CiType> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM ci_type ORDER BY id", Map.of(), ROW_MAPPER);
    }

    public boolean existsByCode(String code) {
        Boolean exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM ci_type WHERE code = :code)",
                Map.of("code", code), Boolean.class);
        return Boolean.TRUE.equals(exists);
    }
}