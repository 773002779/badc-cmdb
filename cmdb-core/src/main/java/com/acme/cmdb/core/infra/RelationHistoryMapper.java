package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.domain.RelationHistory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Repository for {@code relation_history}. */
@Repository
public class RelationHistoryMapper {

    private static final String COLUMNS =
            "id, relation_id, change_type, before_json, after_json, operator, created_at";

    private static final RowMapper<RelationHistory> ROW_MAPPER = (rs, rowNum) ->
            new RelationHistory(
                    rs.getLong("id"),
                    CiMapper.readUuid(rs, "relation_id"),
                    rs.getString("change_type"),
                    CiMapper.readAttrsNullable(rs.getString("before_json")),
                    CiMapper.readAttrsNullable(rs.getString("after_json")),
                    rs.getString("operator"),
                    CiMapper.readInstant(rs, "created_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public RelationHistoryMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(RelationHistory history) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("relationId", history.relationId().toString())
                .addValue("changeType", history.changeType())
                .addValue("beforeJson", CiMapper.writeJson(history.before()))
                .addValue("afterJson", CiMapper.writeJson(history.after()))
                .addValue("operator", history.operator())
                .addValue("createdAt", CiMapper.timestamp(history.createdAt()));
        jdbc.update("""
                INSERT INTO relation_history (relation_id, change_type, before_json, after_json,
                                              operator, created_at)
                VALUES (CAST(:relationId AS uuid), :changeType, CAST(:beforeJson AS jsonb),
                        CAST(:afterJson AS jsonb), :operator, :createdAt)
                """, params);
    }

    public int countByRelation(UUID relationId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM relation_history WHERE relation_id = CAST(:id AS uuid)",
                Map.of("id", relationId.toString()), Integer.class);
        return count == null ? 0 : count;
    }

    public List<RelationHistory> findByRelation(UUID relationId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM relation_history "
                        + "WHERE relation_id = CAST(:id AS uuid) ORDER BY id",
                Map.of("id", relationId.toString()), ROW_MAPPER);
    }
}