package com.acme.cmdb.quality.infra;

import com.acme.cmdb.quality.domain.QualityRule;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Repository of {@code quality_rule}. */
@Repository
public class QualityRuleMapper {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private static final String COLUMNS =
            "id, code, name, dimension, rule_type, target_type, params, level, enabled, description";

    private static final RowMapper<QualityRule> ROW = (rs, rowNum) -> new QualityRule(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("dimension"),
            rs.getString("rule_type"),
            rs.getString("target_type"),
            readParams(rs.getString("params")),
            rs.getString("level"),
            rs.getBoolean("enabled"),
            rs.getString("description"));

    private final NamedParameterJdbcTemplate jdbc;

    public QualityRuleMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<QualityRule> findAll() {
        return jdbc.query("SELECT " + COLUMNS + " FROM quality_rule ORDER BY dimension, code", ROW);
    }

    public List<QualityRule> findEnabled() {
        return jdbc.query("SELECT " + COLUMNS + " FROM quality_rule WHERE enabled ORDER BY id",
                ROW);
    }

    public Optional<QualityRule> findById(long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM quality_rule WHERE id = :id",
                Map.of("id", id), ROW).stream().findFirst();
    }

    public long insert(QualityRule rule) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("code", rule.code())
                .addValue("name", rule.name())
                .addValue("dimension", rule.dimension())
                .addValue("ruleType", rule.ruleType())
                .addValue("targetType", rule.targetType())
                .addValue("params", writeJson(rule.params()))
                .addValue("level", rule.level())
                .addValue("enabled", rule.enabled())
                .addValue("description", rule.description());
        Long id = jdbc.queryForObject("""
                INSERT INTO quality_rule (code, name, dimension, rule_type, target_type,
                                          params, level, enabled, description)
                VALUES (:code, :name, :dimension, :ruleType, :targetType,
                        CAST(:params AS jsonb), :level, :enabled, :description)
                RETURNING id
                """, params, Long.class);
        return id == null ? 0 : id;
    }

    static Map<String, Object> readParams(String json) {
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
            throw new IllegalArgumentException("Rule params are not serializable", e);
        }
    }
}
