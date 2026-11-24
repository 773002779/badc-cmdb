package com.acme.cmdb.discovery.app;

import java.util.List;
import java.util.Map;

/** Input of the cloud-account test/save workflow; secrets never leave the server. */
public record CloudAccountCommand(
        String provider,
        String accountId,
        String alias,
        List<String> regions,
        Map<String, String> credentials,
        String testToken) {

    public CloudAccountCommand {
        regions = regions == null ? List.of() : List.copyOf(regions);
        credentials = credentials == null ? Map.of() : Map.copyOf(credentials);
    }
}