package com.acme.cmdb.common.audit;

/**
 * One auditable state change.
 *
 * <p>The JSON documents stay strings so the persistence layer owns
 * serialization and hash-chaining. {@code ip}/{@code ua} are filled in by the
 * HTTP layer when the change originated from a request; background collectors
 * leave them {@code null}.</p>
 */
public record AuditEntry(
        String actor,
        String action,
        String objectType,
        String objectId,
        String beforeJson,
        String afterJson,
        String requestId,
        String ip,
        String ua) {

    /** Compatibility constructor for background writers that have no request context. */
    public AuditEntry(String actor, String action, String objectType, String objectId,
                      String beforeJson, String afterJson, String requestId) {
        this(actor, action, objectType, objectId, beforeJson, afterJson, requestId, null, null);
    }
}