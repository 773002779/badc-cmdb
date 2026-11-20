package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.domain.CiHistory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Repository for {@code ci_history}. */
@Repository
public class CiHistoryMapper {

    private static final String COLUMNS =
            "id, ci_id, change_type, before_json, after_json, operator, source, request_id, "
                    + "created_at";

    private static final RowMapper<CiHistory> ROW_MAPPER = (rs, rowNum) -> new CiHistory(
            rs.getLong("id"),
            CiMapper.readUuid(rs, "ci_id"),
            rs.getString("change_type"),
            CiMapper.readAttrsNullable(rs.getString("before_json")),
            CiMapper.readAttrsNullable(rs.getString("after_json")),
            rs.getString("operator"),
            rs.getString("source"),
            rs.getString("request_id"),
            CiMapper.readInstant(rs, "created_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public CiHistoryMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(CiHistory history) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciId", history.ciId().toString())
                .addValue("changeType", history.changeType())
                .addValue("beforeJson", CiMapper.writeJson(history.before()))
                .addValue("afterJson", CiMapper.writeJson(history.after()))
                .addValue("operator", history.operator())
                .addValue("source", history.source())
                .addValue("requestId", history.requestId())
                .addValue("createdAt", CiMapper.timestamp(history.createdAt()));

        jdbc.update("""
                INSERT INTO ci_history (ci_id, change_type, before_json, after_json, operator,
                                        source, request_id, created_at)
                VALUES (CAST(:ciId AS uuid), :changeType, CAST(:beforeJson AS jsonb),
                        CAST(:afterJson AS jsonb), :operator, :source, :requestId, :createdAt)
                """, params);
    }

    public int countByCi(UUID ciId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM ci_history WHERE ci_id = CAST(:ciId AS uuid)",
                Map.of("ciId", ciId.toString()), Integer.class);
        return count == null ? 0 : count;
    }

    public List<CiHistory> findByCi(UUID ciId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM ci_history "
                        + "WHERE ci_id = CAST(:ciId AS uuid) ORDER BY id",
                Map.of("ciId", ciId.toString()), ROW_MAPPER);
    }
}