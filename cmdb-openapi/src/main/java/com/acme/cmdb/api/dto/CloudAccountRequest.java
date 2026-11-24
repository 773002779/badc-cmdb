package com.acme.cmdb.api.dto;

import com.acme.cmdb.discovery.app.CloudAccountCommand;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

/** Cloud-account test/save payload; {@code test_token} is required for save. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CloudAccountRequest(
        String provider,
        String accountId,
        String alias,
        List<String> regions,
        Map<String, String> credentials,
        String testToken) {

    public CloudAccountCommand toCommand() {
        return new CloudAccountCommand(provider, accountId, alias, regions, credentials, testToken);
    }
}