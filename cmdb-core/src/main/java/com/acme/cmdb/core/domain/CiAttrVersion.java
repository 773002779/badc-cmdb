package com.acme.cmdb.core.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One attribute-level history row ({@code ci_attr_version}).
 *
 * <p>Only attributes that actually changed are recorded; the row keeps the
 * provenance of the winning value (source, confidence, operator, request) so
 * that the authority resolution of design 4.2 stays auditable and can detect
 * future conflicts.</p>
 *
 * @param value {@code null} means the attribute was removed by this change
 */
public record CiAttrVersion(
        Long id,
        UUID ciId,
        String attrCode,
        Object value,
        String source,
        BigDecimal confidence,
        String changedBy,
        Instant changedAt,
        String requestId) {

    public static CiAttrVersion of(UUID ciId, String attrCode, Object value, String source,
                                   BigDecimal confidence, String changedBy, Instant changedAt,
                                   String requestId) {
        return new CiAttrVersion(null, ciId, attrCode, value, source, confidence, changedBy,
                changedAt, requestId);
    }
}