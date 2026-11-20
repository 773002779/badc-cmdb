package com.acme.cmdb.api.dto;

import java.math.BigDecimal;

/**
 * Response view of a relation type.
 */
public record RelTypeView(
        long id,
        String code,
        String name,
        String srcTypeCode,
        String dstTypeCode,
        String direction,
        String cardinality,
        boolean impactEdge,
        BigDecimal weight,
        String description) {
}