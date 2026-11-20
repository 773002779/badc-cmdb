package com.acme.cmdb.model.infra;

import com.acme.cmdb.model.domain.AttrDef;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * Hand-written Spring JDBC repository for {@code attr_def}.
 *
 * <p>{@code enum_values} and {@code default_value} are {@code jsonb} columns in
 * PostgreSQL. They are bound as JSON text with an explicit
 * {@code CAST(:x AS jsonb)} so the driver does not need Hibernate or a custom
 * type handler.</p>
 */
@Repository
public class AttrDefMapper {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
    };

    private static final String COLUMNS =
            "id, ci_type_id, code, name, data_type, required, enum_values, default_value, "
                    + "validator, sensitive, authority, searchable, sort_no, description";

    private static final RowMapper<AttrDef> ROW_MAPPER = (rs, rowNum) -> new AttrDef(
            rs.getLong("id"),
            rs.getLong("ci_type_id"),
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("data_type"),
            rs.getBoolean("required"),
            readEnumValues(rs.getString("enum_values")),
            readJsonValue(rs.getString("default_value")),
            rs.getString("validator"),
            rs.getBoolean("sensitive"),
            rs.getString("authority"),
            rs.getBoolean("searchable"),
            rs.getInt("sort_no"),
            rs.getString("description"));

    private final NamedParameterJdbcTemplate jdbc;

    public AttrDefMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(AttrDef attr) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciTypeId", attr.ciTypeId())
                .addValue("code", attr.code())
                .addValue("name", attr.name())
                .addValue("dataType", attr.dataType())
                .addValue("required", attr.required())
                .addValue("enumValues", toJson(attr.enumValues().isEmpty() ? null : attr.enumValues()))
                .addValue("defaultValue", toJson(attr.defaultValue()))
                .addValue("validator", attr.validator())
                .addValue("sensitive", attr.sensitive())
                .addValue("authority", attr.authority())
                .addValue("searchable", attr.searchable())
                .addValue("sortNo", attr.sortNo())
                .addValue("description", attr.description());

        jdbc.update("""
                INSERT INTO attr_def (ci_type_id, code, name, data_type, required, enum_values,
                                      default_value, validator, sensitive, authority, searchable,
                                      sort_no, description)
                VALUES (:ciTypeId, :code, :name, :dataType, :required, CAST(:enumValues AS jsonb),
                        CAST(:defaultValue AS jsonb), :validator, :sensitive, :authority,
                        :searchable, :sortNo, :description)
                """, params);
    }

    public List<AttrDef> findByTypeId(long ciTypeId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM attr_def WHERE ci_type_id = :ciTypeId "
                        + "ORDER BY sort_no, code",
                Map.of("ciTypeId", ciTypeId), ROW_MAPPER);
    }

    private static String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot serialize attribute value as JSON: " + value, e);
        }
    }

    private static List<String> readEnumValues(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return JSON.readValue(json, STRING_LIST);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupted attr_def.enum_values JSON: " + json, e);
        }
    }

    private static Object readJsonValue(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, Object.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupted attr_def.default_value JSON: " + json, e);
        }
    }
}