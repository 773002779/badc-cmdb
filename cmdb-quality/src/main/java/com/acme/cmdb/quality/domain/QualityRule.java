package com.acme.cmdb.quality.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

/** One declarative quality rule ({@code quality_rule}). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QualityRule(
        long id,
        String code,
        String name,
        String dimension,
        String ruleType,
        String targetType,
        Map<String, Object> params,
        String level,
        boolean enabled,
        String description) {

    public QualityRule {
        params = params == null ? Map.of() : Map.copyOf(params);
    }

    @JsonIgnore
    public boolean appliesTo(String typeCode) {
        return "*".equals(targetType) || targetType.equals(typeCode);
    }
}
