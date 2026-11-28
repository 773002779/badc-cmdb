package com.acme.cmdb.quality.domain;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.UUID;

/**
 * A governance task ({@code governance_task}, M2-3).
 *
 * <p>Status machine: {@code open -> assigned -> fixed -> verified -> closed},
 * with {@code ignored} reachable from every open state and {@code verified ->
 * open} when the review fails. Tasks are derived from a quality issue
 * ({@code issueId}) or created by hand for a CI.</p>
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GovernanceTask(
        UUID id,
        String sourceKey,
        UUID issueId,
        UUID ciId,
        String ciName,
        String title,
        String description,
        String assignee,
        String status,
        String priority,
        Instant dueAt,
        Instant closedAt,
        String comment,
        String createdBy,
        Instant createdAt,
        Instant updatedAt,
        boolean overdue) {

    public static final String OPEN = "open";
    public static final String ASSIGNED = "assigned";
    public static final String FIXED = "fixed";
    public static final String VERIFIED = "verified";
    public static final String CLOSED = "closed";
    public static final String IGNORED = "ignored";

    public boolean active() {
        return !CLOSED.equals(status) && !IGNORED.equals(status);
    }
}