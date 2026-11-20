package com.acme.cmdb.common.audit;

/**
 * One auditable state change. JSON fields stay strings so the persistence layer
 * (Task 10) owns serialization and hash-chaining.
 */
public record AuditEntry(
        String actor,
        String action,
        String objectType,
        String objectId,
        String beforeJson,
        String afterJson,
        String requestId) {
}