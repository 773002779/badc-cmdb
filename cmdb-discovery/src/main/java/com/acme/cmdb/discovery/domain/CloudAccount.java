package com.acme.cmdb.discovery.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One cloud account ({@code cloud_account}); the credential cipher is never exposed by an API. */
public record CloudAccount(
        long id,
        String provider,
        String accountId,
        String alias,
        String credentialCipher,
        String credentialKeyId,
        List<String> regions,
        String status,
        Instant lastCheckAt,
        Map<String, Object> lastCheckResult,
        Instant createdAt) {

    public static final String STATUS_ACTIVE = "active";

    public CloudAccount {
        regions = regions == null ? List.of() : List.copyOf(regions);
        status = status == null ? STATUS_ACTIVE : status;
        lastCheckResult = lastCheckResult == null ? Map.of()
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(lastCheckResult));
    }

    /** Pre-Task-10 signature kept for callers that do not read the last check result. */
    public CloudAccount(long id, String provider, String accountId, String alias,
                        String credentialCipher, String credentialKeyId, List<String> regions,
                        String status, Instant lastCheckAt, Instant createdAt) {
        this(id, provider, accountId, alias, credentialCipher, credentialKeyId, regions, status,
                lastCheckAt, Map.of(), createdAt);
    }
}