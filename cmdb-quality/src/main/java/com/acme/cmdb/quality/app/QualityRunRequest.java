package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/** Scope of one quality run: {@code all}, a CI type code, or {@code ci:<uuid>}. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QualityRunRequest(String scope, String trigger) {

    public QualityRunRequest {
        scope = scope == null || scope.isBlank() ? "all" : scope.trim();
        trigger = trigger == null || trigger.isBlank() ? "manual" : trigger.trim();
    }

    public static QualityRunRequest all(String trigger) {
        return new QualityRunRequest("all", trigger);
    }
}
