package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.Values;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Field-level authority arbitration (API design 4.2).
 *
 * <ol>
 *   <li>candidates whose {@code source} equals the attribute authority
 *       ({@code attr_def.authority}) are preferred;</li>
 *   <li>otherwise the highest confidence wins;</li>
 *   <li>otherwise the newest observation ({@code at}) wins;</li>
 *   <li>when the leading candidates are still tied (same confidence and same
 *       {@code at}) and their values differ, a conflict is reported. The caller
 *       keeps the current value and opens a {@code reconcile_conflict}.</li>
 * </ol>
 *
 * <p>Lock handling is intentionally <em>not</em> part of this class: locks are a
 * property of a CI instance ({@code ci_lock.ci_id, attr_code}), so
 * {@link CiWriteService} applies them before calling the resolver.</p>
 */
@Component
public class AuthorityResolver {

    /**
     * Arbitration without a meta-model authority. Kept as the public contract of
     * the implementation plan; the write path uses the three-argument overload
     * with {@code attr_def.authority}.
     */
    public ResolveResult resolve(String attrCode, List<Candidate> candidates) {
        return resolve(attrCode, candidates, null);
    }

    /**
     * @param attrCode  attribute code (used for diagnostics only)
     * @param candidates observations of the same reconciliation round
     * @param authority {@code attr_def.authority}; {@code null} when the
     *                  attribute is not declared by the CI type
     */
    public ResolveResult resolve(String attrCode, List<Candidate> candidates, String authority) {
        Objects.requireNonNull(attrCode, "attrCode");
        List<Candidate> all = normalize(candidates);
        if (all.isEmpty()) {
            return new ResolveResult(null, null, null, false, List.of());
        }

        List<Candidate> pool = new ArrayList<>();
        if (authority != null && !authority.isBlank()) {
            for (Candidate candidate : all) {
                if (candidate.source() != null && candidate.source().equalsIgnoreCase(authority)) {
                    pool.add(candidate);
                }
            }
        }
        if (pool.isEmpty()) {
            pool.addAll(all);
        }

        List<Candidate> sorted = new ArrayList<>(pool);
        sorted.sort(Comparator.comparing(Candidate::effectiveConfidence).reversed()
                .thenComparing(Candidate::effectiveAt, Comparator.reverseOrder()));

        Candidate leader = sorted.get(0);
        List<Candidate> top = new ArrayList<>();
        for (Candidate candidate : sorted) {
            if (candidate.effectiveConfidence().compareTo(leader.effectiveConfidence()) == 0
                    && candidate.effectiveAt().equals(leader.effectiveAt())) {
                top.add(candidate);
            }
        }

        if (top.size() > 1 && !sameValue(top)) {
            // Still tied and disagreeing: do not guess, report the conflict.
            return new ResolveResult(null, null, null, true, all);
        }
        return new ResolveResult(leader.value(), leader.source(), leader.effectiveConfidence(), false,
                all);
    }

    private static List<Candidate> normalize(List<Candidate> candidates) {
        if (candidates == null) {
            return List.of();
        }
        List<Candidate> normalized = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) {
            if (candidate != null) {
                normalized.add(candidate);
            }
        }
        return normalized;
    }

    private static boolean sameValue(List<Candidate> candidates) {
        Object first = candidates.get(0).value();
        for (int i = 1; i < candidates.size(); i++) {
            if (!Values.sameValue(first, candidates.get(i).value())) {
                return false;
            }
        }
        return true;
    }
}