package com.acme.cmdb.quality.infra;

import com.acme.cmdb.quality.app.AccuracyReport;
import com.acme.cmdb.quality.app.SampleFilter;
import com.acme.cmdb.quality.app.SamplePage;
import com.acme.cmdb.quality.domain.QualitySampleView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Repository of {@code quality_sample} (FR-DQ-06). */
@Repository
public class QualitySampleMapper {

    /** One sampling stratum: CI type plus the key attribute verified in it. */
    public record KeyAttr(long typeId, String typeCode, String attrCode) {
    }

    /** Raw counters of one period. */
    public record Stats(int samples, int checked, int correct) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String SELECT = """
            SELECT s.id, s.period, s.ci_id, c.name AS ci_name, s.ci_type, s.attr_code,
                   s.system_value, s.actual_value, s.verified, s.note, s.sampled_at,
                   s.verified_by, s.verified_at
              FROM quality_sample s LEFT JOIN ci c ON c.id = s.ci_id
            """;

    private static final RowMapper<QualitySampleView> ROW = (rs, rowNum) ->
            new QualitySampleView(
                    rs.getLong("id"),
                    rs.getString("period"),
                    UUID.fromString(rs.getString("ci_id")),
                    rs.getString("ci_name"),
                    rs.getString("ci_type"),
                    rs.getString("attr_code"),
                    readJson(rs.getString("system_value")),
                    readJson(rs.getString("actual_value")),
                    rs.getObject("verified") == null ? null : rs.getBoolean("verified"),
                    rs.getString("note"),
                    rs.getTimestamp("sampled_at").toInstant(),
                    rs.getString("verified_by"),
                    rs.getTimestamp("verified_at") == null ? null
                            : rs.getTimestamp("verified_at").toInstant());

    private final NamedParameterJdbcTemplate jdbc;

    public QualitySampleMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Key attribute per enabled CI type: the first required attribute, else the
     * first declared attribute. Types without attributes are not sampled.
     */
    public List<KeyAttr> keyAttributes() {
        return jdbc.query("""
                SELECT t.id AS type_id, t.code AS type_code,
                       (SELECT a.code FROM attr_def a WHERE a.ci_type_id = t.id
                         ORDER BY a.required DESC, a.sort_no, a.code LIMIT 1) AS attr_code
                  FROM ci_type t
                 WHERE t.enabled
                 ORDER BY t.code
                """, (rs, rowNum) -> new KeyAttr(rs.getLong("type_id"),
                rs.getString("type_code"), rs.getString("attr_code")));
    }

    /** Random sample of one stratum; existing rows of the period are kept. */
    public int generate(String period, String typeCode, long typeId, String attrCode,
                        int limit) {
        return jdbc.update("""
                INSERT INTO quality_sample (period, ci_id, ci_type, attr_code, system_value)
                SELECT :period, c.id, :ciType, :attrCode, c.attrs -> :attrCode
                  FROM ci c
                 WHERE c.type_id = :typeId
                   AND c.deleted_at IS NULL
                   AND c.status IN ('in_use', 'offline', 'maintenance')
                 ORDER BY random()
                 LIMIT :limit
                ON CONFLICT (period, ci_id, attr_code) DO NOTHING
                """, new MapSqlParameterSource()
                .addValue("period", period)
                .addValue("ciType", typeCode)
                .addValue("attrCode", attrCode)
                .addValue("typeId", typeId)
                .addValue("limit", Math.max(1, limit)));
    }

    public SamplePage find(SampleFilter filter) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", filter.limit())
                .addValue("offset", filter.offset());
        String where = where(filter, params);
        List<QualitySampleView> items = jdbc.query(SELECT + where
                + " ORDER BY s.verified_at NULLS FIRST, s.id LIMIT :limit OFFSET :offset",
                params, ROW);
        Integer total = jdbc.queryForObject("SELECT count(*) FROM quality_sample s"
                + where.replace("s.", "s."), params, Integer.class);
        return new SamplePage(items, total == null ? 0 : total, filter.limit(), filter.offset());
    }

    public Optional<QualitySampleView> findById(long id) {
        return jdbc.query(SELECT + " WHERE s.id = :id", Map.of("id", id), ROW)
                .stream().findFirst();
    }

    /** Freezes the verdict of a pending sample; 0 means already verified. */
    public int verify(long id, Object actualValue, boolean correct, String note, String operator) {
        return jdbc.update("""
                UPDATE quality_sample
                   SET actual_value = CAST(:actual AS jsonb), verified = :correct,
                       note = :note, verified_by = :operator, verified_at = now()
                 WHERE id = :id AND verified_at IS NULL
                """, new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("actual", writeJson(actualValue))
                .addValue("correct", correct)
                .addValue("note", note)
                .addValue("operator", operator));
    }

    public Stats stats(String period) {
        return jdbc.query("""
                SELECT count(*) AS samples,
                       count(*) FILTER (WHERE verified_at IS NOT NULL) AS checked,
                       count(*) FILTER (WHERE verified IS TRUE) AS correct
                  FROM quality_sample WHERE period = :period
                """, Map.of("period", period), rs -> {
            rs.next();
            return new Stats(rs.getInt("samples"), rs.getInt("checked"), rs.getInt("correct"));
        });
    }

    public List<AccuracyReport.TypeAccuracy> accuracyByType(String period) {
        return jdbc.query("""
                SELECT ci_type, count(*) AS samples,
                       count(*) FILTER (WHERE verified_at IS NOT NULL) AS checked,
                       count(*) FILTER (WHERE verified IS TRUE) AS correct
                  FROM quality_sample WHERE period = :period
                 GROUP BY ci_type ORDER BY ci_type
                """, Map.of("period", period), (rs, rowNum) -> {
            int checked = rs.getInt("checked");
            int correct = rs.getInt("correct");
            return new AccuracyReport.TypeAccuracy(rs.getString("ci_type"),
                    rs.getInt("samples"), checked, correct, rate(correct, checked));
        });
    }

    public static double rate(int numerator, int denominator) {
        return denominator == 0 ? 0d : Math.round(numerator * 1000d / denominator) / 10d;
    }

    private static String where(SampleFilter filter, MapSqlParameterSource params) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (filter.period() != null) {
            where.append(" AND s.period = :period");
            params.addValue("period", filter.period());
        }
        if (filter.ciType() != null) {
            where.append(" AND s.ci_type = :ciType");
            params.addValue("ciType", filter.ciType());
        }
        if ("pending".equals(filter.status())) {
            where.append(" AND s.verified_at IS NULL");
        } else if ("correct".equals(filter.status())) {
            where.append(" AND s.verified IS TRUE");
        } else if ("incorrect".equals(filter.status())) {
            where.append(" AND s.verified IS FALSE");
        }
        return where.toString();
    }

    private static Object readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }

    private static String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalArgumentException("Sample value is not serializable", e);
        }
    }
}