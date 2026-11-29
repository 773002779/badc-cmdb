package com.acme.cmdb.quality.infra;

import com.acme.cmdb.quality.domain.QualityReportView;
import com.acme.cmdb.quality.domain.ReportSubscriptionView;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Repository of {@code quality_report} and its subscriptions. */
@Repository
public class QualityReportMapper {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private static final String REPORT_COLUMNS =
            "id, period_type, period_start, period_end, generated_at, payload";

    private static final RowMapper<QualityReportView> REPORT_ROW = (rs, rowNum) ->
            new QualityReportView(rs.getLong("id"), rs.getString("period_type"),
                    rs.getDate("period_start").toLocalDate(),
                    rs.getDate("period_end").toLocalDate(),
                    rs.getTimestamp("generated_at").toInstant(),
                    readJson(rs.getString("payload")));

    private static final RowMapper<ReportSubscriptionView> SUB_ROW = (rs, rowNum) ->
            new ReportSubscriptionView(rs.getLong("id"), rs.getString("name"),
                    rs.getString("period_type"), rs.getString("recipients"),
                    rs.getBoolean("enabled"), rs.getString("created_by"),
                    rs.getTimestamp("created_at").toInstant());

    private final NamedParameterJdbcTemplate jdbc;

    public QualityReportMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One report per (type, period start); regenerating replaces the payload. */
    public long upsert(String periodType, LocalDate start, LocalDate end,
                       Map<String, Object> payload) {
        Long id = jdbc.queryForObject("""
                INSERT INTO quality_report (period_type, period_start, period_end, payload)
                VALUES (:type, :start, :end, CAST(:payload AS jsonb))
                ON CONFLICT (period_type, period_start) DO UPDATE
                   SET period_end = EXCLUDED.period_end,
                       payload = EXCLUDED.payload,
                       generated_at = now()
                RETURNING id
                """, new MapSqlParameterSource()
                .addValue("type", periodType)
                .addValue("start", start)
                .addValue("end", end)
                .addValue("payload", writeJson(payload)), Long.class);
        return id == null ? 0 : id;
    }

    public java.util.Optional<QualityReportView> findById(long id) {
        return jdbc.query("SELECT " + REPORT_COLUMNS + " FROM quality_report WHERE id = :id",
                Map.of("id", id), REPORT_ROW).stream().findFirst();
    }

    public List<QualityReportView> list(String periodType, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", Math.max(1, Math.min(limit, 100)));
        String where = "";
        if (periodType != null && !periodType.isBlank()) {
            where = " WHERE period_type = :type";
            params.addValue("type", periodType.trim());
        }
        return jdbc.query("SELECT " + REPORT_COLUMNS + " FROM quality_report" + where
                + " ORDER BY period_start DESC, id DESC LIMIT :limit", params, REPORT_ROW);
    }

    // ------------------------------------------------------------------
    // Subscriptions
    // ------------------------------------------------------------------

    public long insertSubscription(String name, String periodType, String recipients,
                                   String operator) {
        Long id = jdbc.queryForObject("""
                INSERT INTO quality_report_subscription (name, period_type, recipients, created_by)
                VALUES (:name, :type, :recipients, :operator) RETURNING id
                """, new MapSqlParameterSource()
                .addValue("name", name)
                .addValue("type", periodType)
                .addValue("recipients", recipients)
                .addValue("operator", operator), Long.class);
        return id == null ? 0 : id;
    }

    public List<ReportSubscriptionView> subscriptions() {
        return jdbc.query("""
                SELECT id, name, period_type, recipients, enabled, created_by, created_at
                  FROM quality_report_subscription ORDER BY id
                """, SUB_ROW);
    }

    public List<ReportSubscriptionView> subscriptionsFor(String periodType) {
        return jdbc.query("""
                SELECT id, name, period_type, recipients, enabled, created_by, created_at
                  FROM quality_report_subscription
                 WHERE period_type = :type AND enabled ORDER BY id
                """, Map.of("type", periodType), SUB_ROW);
    }

    public int deleteSubscription(long id) {
        return jdbc.update("DELETE FROM quality_report_subscription WHERE id = :id",
                Map.of("id", id));
    }

    public void recordDelivery(long reportId, long subscriptionId, String target,
                               String status, String error) {
        jdbc.update("""
                INSERT INTO quality_report_delivery (report_id, subscription_id, target, status,
                                                     error, sent_at)
                VALUES (:report, :subscription, :target, :status, :error,
                        CASE WHEN :status = 'sent' THEN now() ELSE NULL END)
                """, new MapSqlParameterSource()
                .addValue("report", reportId)
                .addValue("subscription", subscriptionId)
                .addValue("target", target)
                .addValue("status", status)
                .addValue("error", error));
    }

    private static Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return JSON.readValue(json, MAP);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String writeJson(Map<String, Object> value) {
        try {
            return JSON.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            throw new IllegalArgumentException("Report payload is not serializable", e);
        }
    }
}