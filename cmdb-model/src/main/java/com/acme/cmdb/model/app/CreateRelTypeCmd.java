package com.acme.cmdb.model.app;

import java.math.BigDecimal;

/**
 * Command to create a relation type.
 *
 * @param code         unique code such as {@code RUNS_ON}
 * @param name         display name
 * @param srcTypeCode  optional source CI type code ({@code null} = any)
 * @param dstTypeCode  optional target CI type code ({@code null} = any)
 * @param direction    OUT/IN/BOTH (defaults to OUT)
 * @param cardinality  1:1/1:N/N:N (defaults to N:N)
 * @param impactEdge   whether it participates in impact analysis (defaults to true)
 * @param weight       traversal weight (defaults to 1.0)
 * @param description  optional description
 */
public record CreateRelTypeCmd(
        String code,
        String name,
        String srcTypeCode,
        String dstTypeCode,
        String direction,
        String cardinality,
        Boolean impactEdge,
        BigDecimal weight,
        String description) {

    public CreateRelTypeCmd(String code, String name) {
        this(code, name, null, null, null, null, null, null, null);
    }
}