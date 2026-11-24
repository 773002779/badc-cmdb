package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.domain.Relation;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Hand-written Spring JDBC repository for {@code relation}. */
@Repository
public class RelationMapper {

    private static final String COLUMNS =
            "id, tenant_id, type_id, src_id, dst_id, source, confidence, props, valid_from, "
                    + "valid_to, created_by, created_at";

    private static final RowMapper<Relation> ROW_MAPPER = (rs, rowNum) -> new Relation(
            CiMapper.readUuid(rs, "id"),
            rs.getString("tenant_id"),
            rs.getLong("type_id"),
            CiMapper.readUuid(rs, "src_id"),
            CiMapper.readUuid(rs, "dst_id"),
            rs.getString("source"),
            rs.getBigDecimal("confidence"),
            CiMapper.readAttrs(rs.getString("props")),
            CiMapper.readInstant(rs, "valid_from"),
            CiMapper.readInstant(rs, "valid_to"),
            rs.getString("created_by"),
            CiMapper.readInstant(rs, "created_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public RelationMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Relation relation) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", relation.id().toString())
                .addValue("tenantId", relation.tenantId())
                .addValue("typeId", relation.typeId())
                .addValue("srcId", relation.srcId().toString())
                .addValue("dstId", relation.dstId().toString())
                .addValue("source", relation.source())
                .addValue("confidence", relation.confidence())
                .addValue("props", CiMapper.writeJson(relation.props()))
                .addValue("validFrom", CiMapper.timestamp(relation.validFrom()))
                .addValue("validTo", CiMapper.timestamp(relation.validTo()))
                .addValue("createdBy", relation.createdBy())
                .addValue("createdAt", CiMapper.timestamp(relation.createdAt()));
        jdbc.update("""
                INSERT INTO relation (id, tenant_id, type_id, src_id, dst_id, source,
                                      confidence, props, valid_from, valid_to, created_by,
                                      created_at)
                VALUES (CAST(:id AS uuid), :tenantId, :typeId, CAST(:srcId AS uuid),
                        CAST(:dstId AS uuid), :source, :confidence, CAST(:props AS jsonb),
                        :validFrom, :validTo, :createdBy, :createdAt)
                """, params);
    }

    public Optional<Relation> findById(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM relation WHERE id = CAST(:id AS uuid)",
                Map.of("id", id.toString()), ROW_MAPPER).stream().findFirst();
    }

    public Optional<Relation> findActive(long typeId, UUID srcId, UUID dstId) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("typeId", typeId)
                .addValue("srcId", srcId.toString())
                .addValue("dstId", dstId.toString());
        return jdbc.query("SELECT " + COLUMNS + " FROM relation "
                        + "WHERE type_id = :typeId AND src_id = CAST(:srcId AS uuid) "
                        + "AND dst_id = CAST(:dstId AS uuid) AND valid_to IS NULL",
                params, ROW_MAPPER).stream().findFirst();
    }

    /** Marks an active relation expired; returns 0 when it was already expired. */
    public int expire(UUID id, Instant at) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", id.toString())
                .addValue("at", CiMapper.timestamp(at));
        return jdbc.update("UPDATE relation SET valid_to = :at "
                + "WHERE id = CAST(:id AS uuid) AND valid_to IS NULL", params);
    }

    public List<Relation> findAllActive() {
        return jdbc.query("SELECT " + COLUMNS + " FROM relation WHERE valid_to IS NULL "
                + "ORDER BY created_at, id", Map.of(), ROW_MAPPER);
    }

    public List<Relation> findActiveByCi(UUID ciId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM relation "
                        + "WHERE valid_to IS NULL AND (src_id = CAST(:ciId AS uuid) "
                        + "OR dst_id = CAST(:ciId AS uuid)) ORDER BY id",
                Map.of("ciId", ciId.toString()), ROW_MAPPER);
    }

    public List<Relation> findActiveByCi(UUID ciId, boolean outgoing) {
        String column = outgoing ? "src_id" : "dst_id";
        return jdbc.query("SELECT " + COLUMNS + " FROM relation WHERE valid_to IS NULL "
                        + "AND " + column + " = CAST(:ciId AS uuid) ORDER BY id",
                Map.of("ciId", ciId.toString()), ROW_MAPPER);
    }

    public int countActive() {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM relation WHERE valid_to IS NULL", Map.of(), Integer.class);
        return count == null ? 0 : count;
    }
}