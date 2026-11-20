package com.acme.cmdb.model.domain;

import java.math.BigDecimal;

/**
 * Definition of a relation type between two CI types.
 *
 * <p>A {@code null} {@link #srcTypeId()} or {@link #dstTypeId()} means "any CI
 * type", which is how the seeded reference data is declared.</p>
 *
 * @param id          surrogate key ({@code null} before insert)
 * @param code        stable, unique code ({@code RUNS_ON})
 * @param name        display name
 * @param srcTypeId   allowed source CI type, {@code null} for any
 * @param dstTypeId   allowed target CI type, {@code null} for any
 * @param direction   {@code OUT}, {@code IN} or {@code BOTH}
 * @param cardinality {@code 1:1}, {@code 1:N} or {@code N:N}
 * @param impactEdge  whether the relation participates in impact analysis
 * @param weight      traversal weight used by impact scoring
 * @param description free-form description
 */
public record RelType(
        Long id,
        String code,
        String name,
        Long srcTypeId,
        Long dstTypeId,
        String direction,
        String cardinality,
        boolean impactEdge,
        BigDecimal weight,
        String description) {
}