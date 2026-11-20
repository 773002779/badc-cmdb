package com.acme.cmdb.model.infra;

import com.acme.cmdb.model.domain.RelType;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Hand-written Spring JDBC repository for {@code rel_type}.
 */
@Repository
public class RelTypeMapper {

    private static final String COLUMNS =
            "id, code, name, src_type_id, dst_type_id, direction, cardinality, impact_edge, weight, description";

    private static final RowMapper<RelType> ROW_MAPPER = (rs, rowNum) -> {
        long srcTypeId = rs.getLong("src_type_id");
        Long src = rs.wasNull() ? null : srcTypeId;
        long dstTypeId = rs.getLong("dst_type_id");
        Long dst = rs.wasNull() ? null : dstTypeId;
        return new RelType(
                rs.getLong("id"),
                rs.getString("code"),
                rs.getString("name"),
                src,
                dst,
                rs.getString("direction"),
                rs.getString("cardinality"),
                rs.getBoolean("impact_edge"),
                rs.getBigDecimal("weight"),
                rs.getString("description"));
    };

    private final NamedParameterJdbcTemplate jdbc;

    public RelTypeMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(RelType relType) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("code", relType.code())
                .addValue("name", relType.name())
                .addValue("srcTypeId", relType.srcTypeId())
                .addValue("dstTypeId", relType.dstTypeId())
                .addValue("direction", relType.direction())
                .addValue("cardinality", relType.cardinality())
                .addValue("impactEdge", relType.impactEdge())
                .addValue("weight", relType.weight() == null ? BigDecimal.ONE : relType.weight())
                .addValue("description", relType.description());

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO rel_type (code, name, src_type_id, dst_type_id, direction,
                                      cardinality, impact_edge, weight, description)
                VALUES (:code, :name, :srcTypeId, :dstTypeId, :direction,
                        :cardinality, :impactEdge, :weight, :description)
                """, params, keyHolder, new String[]{"id"});

        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("rel_type insert did not return a generated id");
        }
        return key.longValue();
    }

    public Optional<RelType> findByCode(String code) {
        List<RelType> rows = jdbc.query("SELECT " + COLUMNS + " FROM rel_type WHERE code = :code",
                Map.of("code", code), ROW_MAPPER);
        return rows.stream().findFirst();
    }

    public List<RelType> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM rel_type ORDER BY id", Map.of(), ROW_MAPPER);
    }

    public boolean existsByCode(String code) {
        Boolean exists = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM rel_type WHERE code = :code)",
                Map.of("code", code), Boolean.class);
        return Boolean.TRUE.equals(exists);
    }
}