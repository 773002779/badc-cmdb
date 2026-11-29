package com.acme.cmdb.quality.infra;

import com.acme.cmdb.quality.app.IssueFilter;
import com.acme.cmdb.quality.domain.QualityIssueView;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Repository of {@code quality_issue}. */
@Repository
public class QualityIssueMapper {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    /** One row of the "top rules" dashboard widget. */
    public record RuleCount(String code, String name, String dimension, String level, int open) {
    }

    /** Closed-loop rate over a window. */
    public record Closure(int resolved, int total) {
    }

    private static final String SELECT = """
            SELECT i.id, i.rule_id, r.code AS rule_code, r.name AS rule_name,
                   r.dimension, i.level, i.ci_id,
                   i.detail ->> 'ci_name' AS ci_name, i.detail ->> 'ci_type' AS ci_type,
                   i.detail ->> 'message' AS message, i.detail, i.status,
                   i.first_seen_at, i.last_seen_at, i.resolved_at
              FROM quality_issue i JOIN quality_rule r ON r.id = i.rule_id
            """;

    private static final RowMapper<QualityIssueView> ROW = (rs, rowNum) -> new QualityIssueView(
            UUID.fromString(rs.getString("id")),
            rs.getLong("rule_id"),
            rs.getString("rule_code"),
            rs.getString("rule_name"),
            rs.getString("dimension"),
            rs.getString("level"),
            UUID.fromString(rs.getString("ci_id")),
            rs.getString("ci_name"),
            rs.getString("ci_type"),
            rs.getString("message"),
            readJson(rs.getString("detail")),
            rs.getString("status"),
            rs.getTimestamp("first_seen_at").toInstant(),
            rs.getTimestamp("last_seen_at").toInstant(),
            rs.getTimestamp("resolved_at") == null ? null
                    : rs.getTimestamp("resolved_at").toInstant());

    private final NamedParameterJdbcTemplate jdbc;

    public QualityIssueMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Result of an upsert: the row id plus whether this run created it. */
    public record Upsert(UUID id, boolean inserted) {
    }

    /** @return the issue row and whether it was inserted by this call. */
    public Upsert upsert(long ruleId, UUID ciId, String level, String dimension,
                         Map<String, Object> detail) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", UUID.randomUUID().toString())
                .addValue("ruleId", ruleId)
                .addValue("ciId", ciId.toString())
                .addValue("level", level)
                .addValue("dimension", dimension)
                .addValue("detail", writeJson(detail));
        return jdbc.queryForObject("""
                INSERT INTO quality_issue (id, rule_id, ci_id, level, dimension, detail)
                VALUES (CAST(:id AS uuid), :ruleId, CAST(:ciId AS uuid), :level, :dimension,
                        CAST(:detail AS jsonb))
                ON CONFLICT (rule_id, ci_id) DO UPDATE
                   SET last_seen_at = now(),
                       level = EXCLUDED.level,
                       dimension = EXCLUDED.dimension,
                       detail = EXCLUDED.detail,
                       status = CASE WHEN quality_issue.status = 'ignored'
                                     THEN 'ignored' ELSE 'open' END,
                       resolved_at = CASE WHEN quality_issue.status = 'ignored'
                                          THEN quality_issue.resolved_at ELSE NULL END
                RETURNING id, (xmax = 0) AS inserted
                """, params, (rs, rowNum) -> new Upsert(
                UUID.fromString(rs.getString("id")), rs.getBoolean("inserted")));
    }

    public java.util.Optional<QualityIssueView> findById(UUID issueId) {
        return jdbc.query(SELECT + " WHERE i.id = CAST(:id AS uuid)",
                Map.of("id", issueId.toString()), ROW).stream().findFirst();
    }

    public int resolveById(UUID issueId) {
        return jdbc.update("""
                UPDATE quality_issue
                   SET status = 'resolved', resolved_at = now()
                 WHERE id = CAST(:id AS uuid) AND status = 'open'
                """, Map.of("id", issueId.toString()));
    }

    public int resolve(long ruleId, UUID ciId) {
        return jdbc.update("""
                UPDATE quality_issue
                   SET status = 'resolved', resolved_at = now()
                 WHERE rule_id = :ruleId AND ci_id = CAST(:ciId AS uuid) AND status = 'open'
                """, new MapSqlParameterSource()
                .addValue("ruleId", ruleId)
                .addValue("ciId", ciId.toString()));
    }

    /** Ignored issues stay accepted: no penalty and no reopen on the next run. */
    public boolean isIgnored(long ruleId, UUID ciId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM quality_issue
                 WHERE rule_id = :ruleId AND ci_id = CAST(:ciId AS uuid)
                   AND status = 'ignored'
                """, new MapSqlParameterSource()
                .addValue("ruleId", ruleId)
                .addValue("ciId", ciId.toString()), Integer.class);
        return count != null && count > 0;
    }

    public int ignore(UUID issueId, String operator) {        return jdbc.update("""
                UPDATE quality_issue
                   SET status = 'ignored', resolved_at = now(),
                       detail = detail || CAST(:operator AS jsonb)
                 WHERE id = CAST(:id AS uuid) AND status = 'open'
                """, new MapSqlParameterSource()
                .addValue("id", issueId.toString())
                .addValue("operator", writeJson(Map.of("ignored_by", operator == null
                        ? "unknown" : operator))));
    }

    public List<QualityIssueView> find(IssueFilter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", filter.limit())
                .addValue("offset", filter.offset());
        String where = where(filter, params);
        return jdbc.query(SELECT + where + " ORDER BY CASE i.level"
                + " WHEN 'blocker' THEN 0 WHEN 'major' THEN 1 WHEN 'warn' THEN 2 ELSE 3 END,"
                + " i.last_seen_at DESC LIMIT :limit OFFSET :offset", params, ROW);
    }

    public int count(IssueFilter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource();
        String where = where(filter, params);
        Integer count = jdbc.queryForObject("SELECT count(*) FROM quality_issue i "
                + "JOIN quality_rule r ON r.id = i.rule_id" + where, params, Integer.class);
        return count == null ? 0 : count;
    }

    public Map<String, Integer> countsBy(String column) {
        String safe = switch (column) {
            case "level" -> "level";
            case "dimension" -> "dimension";
            default -> throw new IllegalArgumentException("Unsupported quality issue column: "
                    + column);
        };
        return jdbc.query("SELECT " + safe + " AS k, count(*) AS c FROM quality_issue "
                + "WHERE status = 'open' GROUP BY " + safe, rs -> {
            Map<String, Integer> counts = new LinkedHashMap<>();
            while (rs.next()) {
                counts.put(rs.getString("k"), rs.getInt("c"));
            }
            return counts;
        });
    }

    public List<RuleCount> topRules(int limit) {
        return jdbc.query("""
                SELECT r.code, r.name, r.dimension, r.level, count(*) AS open_count
                  FROM quality_issue i JOIN quality_rule r ON r.id = i.rule_id
                 WHERE i.status = 'open'
                 GROUP BY r.code, r.name, r.dimension, r.level
                 ORDER BY open_count DESC, r.code
                 LIMIT :limit
                """, Map.of("limit", Math.max(1, limit)), (rs, rowNum) -> new RuleCount(
                rs.getString("code"), rs.getString("name"), rs.getString("dimension"),
                rs.getString("level"), rs.getInt("open_count")));
    }

    public Closure closure(int days) {
        return jdbc.query("""
                SELECT count(*) FILTER (WHERE status = 'resolved') AS resolved,
                       count(*)                                    AS total
                  FROM quality_issue
                 WHERE last_seen_at >= now() - CAST(:days AS interval)
                """, Map.of("days", days + " days"), rs -> {
            rs.next();
            return new Closure(rs.getInt("resolved"), rs.getInt("total"));
        });
    }

    /** Issues first observed in {@code [from, to]} (inclusive dates). */
    public int countOpened(java.time.LocalDate from, java.time.LocalDate to) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM quality_issue
                 WHERE first_seen_at >= CAST(:from AS date)
                   AND first_seen_at < CAST(:to AS date) + interval '1 day'
                """, Map.of("from", from, "to", to), Integer.class);
        return count == null ? 0 : count;
    }

    /** Issues resolved in {@code [from, to]} (inclusive dates). */
    public int countResolved(java.time.LocalDate from, java.time.LocalDate to) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM quality_issue
                 WHERE resolved_at >= CAST(:from AS date)
                   AND resolved_at < CAST(:to AS date) + interval '1 day'
                """, Map.of("from", from, "to", to), Integer.class);
        return count == null ? 0 : count;
    }

    private static String where(IssueFilter filter, MapSqlParameterSource params) {
        StringBuilder where = new StringBuilder(" WHERE i.status = :status");
        params.addValue("status", filter.status());
        if (filter.level() != null) {
            where.append(" AND i.level = :level");
            params.addValue("level", filter.level());
        }
        if (filter.dimension() != null) {
            where.append(" AND i.dimension = :dimension");
            params.addValue("dimension", filter.dimension());
        }
        if (filter.ciId() != null) {
            where.append(" AND i.ci_id = CAST(:ciId AS uuid)");
            params.addValue("ciId", filter.ciId().toString());
        }
        if (filter.ruleId() != null) {
            where.append(" AND i.rule_id = :ruleId");
            params.addValue("ruleId", filter.ruleId());
        }
        return where.toString();
    }

    static Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return JSON.readValue(json, MAP_TYPE);
        } catch (Exception e) {
            return Map.of();
        }
    }

    static String writeJson(Map<String, Object> value) {
        try {
            return JSON.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            throw new IllegalArgumentException("Issue detail is not serializable", e);
        }
    }
}
