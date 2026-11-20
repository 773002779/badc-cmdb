package com.acme.cmdb.core.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A field locked by a human ({@code ci_lock}).
 *
 * <p>Locked fields are never overwritten by non-{@code manual} sources; the
 * write service reports them in {@code CiWriteResult.skippedLocked} instead.</p>
 */
public record CiLock(UUID ciId, String attrCode, String lockedBy, Instant lockedAt, String reason) {
}