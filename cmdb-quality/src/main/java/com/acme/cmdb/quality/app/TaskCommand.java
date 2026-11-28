package com.acme.cmdb.quality.app;

import java.time.Instant;
import java.util.UUID;

/**
 * Input of {@code POST /governance/tasks}.
 *
 * <p>{@code issueId} derives title/CI/priority from the quality issue and is
 * idempotent while that issue has an open task. Without an issue a title is
 * required; {@code ciId} links the task to a CI for the console jump.</p>
 */
public record TaskCommand(
        UUID issueId,
        UUID ciId,
        String title,
        String description,
        String assignee,
        String priority,
        Instant dueAt) {
}