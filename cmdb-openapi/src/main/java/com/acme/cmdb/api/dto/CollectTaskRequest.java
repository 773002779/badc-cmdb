package com.acme.cmdb.api.dto;

import com.acme.cmdb.discovery.app.CollectTaskCommand;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

/** Collect-task create/update payload. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CollectTaskRequest(
        Long accountId,
        String resourceType,
        String mode,
        String cronExpr,
        Boolean enabled,
        Map<String, Object> config) {

    public CollectTaskCommand toCommand(long fallbackAccountId) {
        return new CollectTaskCommand(accountId == null ? fallbackAccountId : accountId,
                resourceType, mode, cronExpr, enabled, config);
    }
}