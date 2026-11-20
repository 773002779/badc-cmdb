package com.acme.cmdb.core.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One attribute-level history row ({@code ci_attr_version}).
 *
 * <p>Only attributes that actually changed are recorded with
 * {@code applied = true}; the row keeps the provenance of the winning value
 * (source, confidence, operator, request) so that the authority resolution of
 * design 4.2 stays auditable and can detect future conflicts.</p>
 *
 * <p>Observations that lost the arbitration (a conflict, or an incoming value
 * overridden by the stored authority source) are recorded with
 * {@code applied = false}. They keep the "never drop an observation" promise
 * without becoming the current-value baseline of {@code findLatestByCi}.</p>
 *
 * @param value   {@code null} means the attribute was removed by this change
 * @param applied false = observation that did not become the stored value
 */
public record CiAttrVersion(
        Long id,
        UUID ciId,
        String attrCode,
        Object value,
        String source,
        BigDecimal confidence,
        boolean applied,
        String changedBy,
        Instant changedAt,
        String requestId) {

    /** A row that became (or removed) the stored value. */
    public static CiAttrVersion of(UUID ciId, String attrCode, Object value, String source,
                                   BigDecimal confidence, String changedBy, Instant changedAt,
                                   String requestId) {
        return new CiAttrVersion(null, ciId, attrCode, value, source, confidence, true, changedBy,
                changedAt, requestId);
    }

    /** A row that recorded an observation which lost the arbitration. */
    public static CiAttrVersion observation(UUID ciId, String attrCode, Object value, String source,
                                            BigDecimal confidence, String changedBy,
                                            Instant changedAt, String requestId) {
        return new CiAttrVersion(null, ciId, attrCode, value, source, confidence, false, changedBy,
                changedAt, requestId);
    }
}