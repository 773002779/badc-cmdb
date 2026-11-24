package com.acme.cmdb.discovery.domain;

import java.time.Instant;
import java.util.List;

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
        Instant createdAt) {

    public static final String STATUS_ACTIVE = "active";

    public CloudAccount {
        regions = regions == null ? List.of() : List.copyOf(regions);
        status = status == null ? STATUS_ACTIVE : status;
    }
}