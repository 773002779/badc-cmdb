package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.Candidate;

import java.math.BigDecimal;
import java.util.List;

/**
 * Result of the authority-resolution algorithm (API design 4.2 as revised by
 * review round 1, item I1).
 *
 * @param value        the value the caller should apply; {@code null} on a
 *                     conflict (the stored value is kept) and when there is no
 *                     value at all
 * @param source       source of the selected value ({@code null} on conflict)
 * @param confidence   confidence of the selected value ({@code null} on conflict)
 * @param conflict     true when the write must keep the stored value and open a
 *                     {@code reconcile_conflict}
 * @param candidates   every candidate that took part in the arbitration
 *                     (incoming observations first, stored value last) - the
 *                     payload of the conflict row
 * @param observations incoming observations that lost the arbitration and must
 *                     be persisted to {@code ci_attr_version} with
 *                     {@code applied=false} (conflict, or an override by the
 *                     stored authority source); empty when the incoming value
 *                     was applied or is identical to the stored value
 */
public record ResolveResult(
        Object value,
        String source,
        BigDecimal confidence,
        boolean conflict,
        List<Candidate> candidates,
        List<Candidate> observations) {

    public ResolveResult {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        observations = observations == null ? List.of() : List.copyOf(observations);
    }
}