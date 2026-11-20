package com.acme.cmdb.common.audit;

/**
 * Destination for audit entries. Persistence is intentionally out of scope here;
 * Task 10 provides the hash-chained database implementation.
 */
@FunctionalInterface
public interface AuditSink {

    void record(AuditEntry entry);
}