package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.Values;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Field-level authority arbitration (API design 4.2, revised by review round 1
 * item I1).
 *
 * <p>Rules, applied to the incoming observations of one attribute and the
 * currently stored value:</p>
 * <ol>
 *   <li>more than one distinct incoming value → <strong>conflict</strong>; every
 *       observation and the stored value are listed in the conflict row, the
 *       stored value is kept;</li>
 *   <li>one incoming value equal to the stored value → no change, no conflict;</li>
 *   <li>one differing incoming value whose source is the attribute authority
 *       ({@code attr_def.authority}) → the incoming value wins, no conflict;</li>
 *   <li>one differing incoming value whose source is <em>not</em> the authority
 *       but the stored value's source is → the stored value is kept, no
 *       conflict, but the overridden observation is still recorded
 *       ({@code applied=false});</li>
 *   <li>otherwise → <strong>conflict</strong>; the incoming observation is
 *       recorded but the stored value is kept.</li>
 * </ol>
 *
 * <p>Lock handling is not part of this class: locks are per
 * {@code (ci_id, attr_code/core column)} and are applied by
 * {@link CiWriteService} before the resolver runs.</p>
 */
@Component
public class AuthorityResolver {

    /**
     * Arbitration without a stored baseline and without a meta-model authority.
     * Kept as the public contract of the implementation plan: multiple distinct
     * values resolve to a conflict, a single value is returned as is.
     */
    public ResolveResult resolve(String attrCode, List<Candidate> candidates) {
        return resolve(attrCode, candidates, null, null);
    }

    /**
     * @param attrCode  attribute code (diagnostics / contract)
     * @param incoming  observations of this reconciliation round
     * @param stored    currently stored value as a candidate, {@code null} when
     *                  the attribute has no value yet
     * @param authority {@code attr_def.authority}; {@code null} when the
     *                  attribute is not declared by the CI type
     */
    public ResolveResult resolve(String attrCode, List<Candidate> incoming, Candidate stored,
                                 String authority) {
        Objects.requireNonNull(attrCode, "attrCode");
        List<Candidate> observations = normalize(incoming);
        List<Candidate> all = new ArrayList<>(observations);
        if (stored != null) {
            all.add(stored);
        }
        if (observations.isEmpty()) {
            return kept(stored, all, List.of());
        }
        if (distinctValues(observations) > 1) {
            return conflict(all, observations);
        }

        Candidate observation = best(observations);
        if (stored == null) {
            return applied(observation, all);
        }
        if (Values.sameValue(observation.value(), stored.value())) {
            return kept(stored, all, List.of());
        }
        if (isAuthority(observation.source(), authority)) {
            return applied(observation, all);
        }
        if (isAuthority(stored.source(), authority)) {
            // Review I1-gap: the overridden observation is recorded too, as a
            // non-applied row, so it is never dropped silently.
            return kept(stored, all, deduplicate(observations));
        }
        return conflict(all, observations);
    }

    private static ResolveResult applied(Candidate observation, List<Candidate> all) {
        return new ResolveResult(observation.value(), observation.source(),
                observation.effectiveConfidence(), false, all, List.of());
    }

    private static ResolveResult kept(Candidate stored, List<Candidate> all,
                                     List<Candidate> observations) {
        if (stored == null) {
            return new ResolveResult(null, null, null, false, all, observations);
        }
        return new ResolveResult(stored.value(), stored.source(),
                stored.effectiveConfidence(), false, all, observations);
    }

    private static ResolveResult conflict(List<Candidate> all, List<Candidate> observations) {
        return new ResolveResult(null, null, null, true, all, deduplicate(observations));
    }

    private static boolean isAuthority(String source, String authority) {
        return authority != null && !authority.isBlank() && source != null
                && source.equalsIgnoreCase(authority);
    }

    private static int distinctValues(List<Candidate> candidates) {
        Map<String, Object> distinct = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            distinct.putIfAbsent(Values.canonical(candidate.value()), candidate);
        }
        return distinct.size();
    }

    /** Best observation of the same value: highest confidence, then newest. */
    private static Candidate best(List<Candidate> candidates) {
        List<Candidate> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparing(Candidate::effectiveConfidence).reversed()
                .thenComparing(Candidate::effectiveAt, Comparator.reverseOrder()));
        return sorted.get(0);
    }

    private static List<Candidate> deduplicate(List<Candidate> candidates) {
        Map<String, Candidate> distinct = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            String key = Values.canonical(candidate.value()) + "|" + candidate.source();
            distinct.putIfAbsent(key, candidate);
        }
        return List.copyOf(distinct.values());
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
}