package com.acme.cmdb.api.dto;

import com.acme.cmdb.serviceview.app.ServiceUpdateCommand;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

/** Metadata patch of a service; attrs follow the same merge semantics as CI writes. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ServiceUpdateRequest(
        String name,
        Map<String, Object> attrs,
        String env,
        Long expectedVersion) {

    public ServiceUpdateCommand toCommand(String operator, String requestId) {
        return new ServiceUpdateCommand(name, attrs, env, expectedVersion, operator, requestId);
    }
}
