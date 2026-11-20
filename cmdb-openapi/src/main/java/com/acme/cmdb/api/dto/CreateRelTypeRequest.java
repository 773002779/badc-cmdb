package com.acme.cmdb.api.dto;

import com.acme.cmdb.model.app.CreateRelTypeCmd;

import java.math.BigDecimal;

/**
 * Request body of {@code POST /api/v1/models/rel-types}.
 */
public record CreateRelTypeRequest(
        String code,
        String name,
        String srcTypeCode,
        String dstTypeCode,
        String direction,
        String cardinality,
        Boolean impactEdge,
        BigDecimal weight,
        String description) {

    public CreateRelTypeCmd toCmd() {
        return new CreateRelTypeCmd(code, name, srcTypeCode, dstTypeCode,
                direction, cardinality, impactEdge, weight, description);
    }
}