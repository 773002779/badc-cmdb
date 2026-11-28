package com.acme.cmdb.quality.domain;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.UUID;

/** One state transition of a governance task (console timeline). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GovernanceTaskEvent(
        long id,
        UUID taskId,
        String action,
        String fromStatus,
        String toStatus,
        String actor,
        String comment,
        Instant createdAt) {
}