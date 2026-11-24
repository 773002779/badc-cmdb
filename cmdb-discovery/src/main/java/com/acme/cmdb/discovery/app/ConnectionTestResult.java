package com.acme.cmdb.discovery.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

/**
 * Outcome of a connection test. {@code testToken} is only present when the test
 * passed and is required by the subsequent save call.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ConnectionTestResult(
        boolean ok,
        boolean live,
        String message,
        List<String> checks,
        String testToken,
        Map<String, Object> details) {

    public ConnectionTestResult {
        checks = checks == null ? List.of() : List.copyOf(checks);
        details = details == null ? Map.of() : Map.copyOf(details);
    }
}