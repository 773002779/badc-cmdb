package com.acme.cmdb.common.audit;

/**
 * Destination for audit entries. Persistence is intentionally out of scope here;
 * Task 10 provides the hash-chained database implementation.
 *
 * <p><strong>Delivery contract.</strong> Every registered sink is invoked
 * <em>after</em> the write transaction has committed (or immediately when the
 * write was not transactional). Implementations MUST persist through an
 * independent connection or an out-of-process queue and MUST NOT rely on the
 * caller's transaction or its {@code DataSource} connection: at the time
 * {@link #record(AuditEntry)} is called the caller's transaction is
 * already committed, and a connection bound to it may have been discarded, so an
 * insert made through it would be silently lost. A failing sink never fails or
 * rolls back the data write; {@code CiWriteService} catches the failure and logs
 * it at {@code ERROR} with the entry's action and object id.</p>
 */
@FunctionalInterface
public interface AuditSink {

    void record(AuditEntry entry);
}