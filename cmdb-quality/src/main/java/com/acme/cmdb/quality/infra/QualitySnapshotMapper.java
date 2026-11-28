package com.acme.cmdb.quality.infra;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Repository of {@code quality_score_snapshot} (daily trend points). */
@Repository
public class QualitySnapshotMapper {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ScoreRow(String scopeType, String scopeId, int score, int issues) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TrendPoint(LocalDate day, int score) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    public QualitySnapshotMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Replaces today's snapshot in one transaction (full runs only). */
    public void replaceToday(List<ScoreRow> rows) {
        jdbc.getJdbcTemplate().execute("DELETE FROM quality_score_snapshot "
                + "WHERE day = current_date");
        if (rows.isEmpty()) {
            return;
        }
        List<MapSqlParameterSource> batch = new ArrayList<>();
        for (ScoreRow row : rows) {
            batch.add(new MapSqlParameterSource()
                    .addValue("scopeType", row.scopeType())
                    .addValue("scopeId", row.scopeId())
                    .addValue("score", row.score())
                    .addValue("issues", row.issues()));
        }
        jdbc.batchUpdate("""
                INSERT INTO quality_score_snapshot (day, scope_type, scope_id, score, issues)
                VALUES (current_date, :scopeType, :scopeId, :score, :issues)
                """, batch.toArray(MapSqlParameterSource[]::new));
    }

    public List<ScoreRow> today() {
        return jdbc.query("""
                SELECT scope_type, scope_id, score, issues
                  FROM quality_score_snapshot WHERE day = current_date
                 ORDER BY scope_type, score DESC
                """, (rs, rowNum) -> new ScoreRow(rs.getString("scope_type"),
                rs.getString("scope_id"), rs.getInt("score"), rs.getInt("issues")));
    }

    /** Average of the type-level snapshots per day (one point per day). */
    public List<TrendPoint> trend(int days) {
        return jdbc.query("""
                SELECT day, round(avg(score))::int AS score
                  FROM quality_score_snapshot
                 WHERE scope_type = 'type' AND day >= current_date - CAST(:days AS interval)
                 GROUP BY day ORDER BY day
                """, Map.of("days", Math.max(1, days) + " days"), (rs, rowNum) ->
                new TrendPoint(rs.getDate("day").toLocalDate(), rs.getInt("score")));
    }
}
