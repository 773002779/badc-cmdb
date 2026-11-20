package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.Candidate;

import java.math.BigDecimal;
import java.util.List;

/**
 * Result of the authority-resolution algorithm (API design 4.2).
 *
 * @param value      value the arbitration selected; {@code null} when no value
 *                   remains (or when a conflict was detected)
 * @param source     source of the selected value ({@code null} on conflict)
 * @param confidence confidence of the selected value ({@code null} on conflict)
 * @param conflict   true when the candidates still disagree after authority,
 *                   confidence and timestamp arbitration; the caller must keep
 *                   the current value and open a {@code reconcile_conflict}
 * @param candidates every candidate that took part in the arbitration
 */
public record ResolveResult(
        Object value,
        String source,
        BigDecimal confidence,
        boolean conflict,
        List<Candidate> candidates) {

    public ResolveResult {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }
}