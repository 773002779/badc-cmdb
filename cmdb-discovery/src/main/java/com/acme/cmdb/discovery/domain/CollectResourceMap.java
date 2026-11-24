package com.acme.cmdb.discovery.domain;

import java.time.Instant;
import java.util.UUID;

/** Cloud resource to CI mapping ({@code collect_resource_map}). */
public record CollectResourceMap(
        long id,
        long accountId,
        String region,
        String resourceType,
        String resourceId,
        UUID ciId,
        String state,
        int missCount,
        Instant lastSeenAt) {

    public static final String PRESENT = "present";
    public static final String MISSING = "missing";
}