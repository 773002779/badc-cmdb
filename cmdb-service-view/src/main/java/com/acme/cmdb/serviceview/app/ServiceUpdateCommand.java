package com.acme.cmdb.serviceview.app;

import java.util.Map;

/** Metadata edit of a service; every field is optional (merge patch). */
public record ServiceUpdateCommand(
        String name,
        Map<String, Object> attrs,
        String env,
        Long expectedVersion,
        String operator,
        String requestId) {

    public ServiceUpdateCommand {
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }
}
