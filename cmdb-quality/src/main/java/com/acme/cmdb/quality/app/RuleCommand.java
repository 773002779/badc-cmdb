package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

/** Create payload of {@code POST /quality/rules}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record RuleCommand(
        String code,
        String name,
        String dimension,
        String ruleType,
        String targetType,
        Map<String, Object> params,
        String level,
        Boolean enabled,
        String description) {

    public RuleCommand {
        params = params == null ? Map.of() : Map.copyOf(params);
    }
}
