package com.acme.cmdb.core;

import com.acme.cmdb.core.app.AuthorityResolver;
import com.acme.cmdb.core.app.ResolveResult;
import com.acme.cmdb.core.domain.Candidate;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests of the authority-resolution algorithm (API design 4.2):
 * authority match first, then confidence, then observation time, then a
 * conflict when the leaders are still tied but disagree.
 */
class AuthorityResolverTest {

    private static final Instant T1 = Instant.parse("2026-11-20T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-20T10:05:00Z");

    private final AuthorityResolver resolver = new AuthorityResolver();

    @Test
    void attribute_authority_beats_higher_confidence() {
        ResolveResult result = resolver.resolve("spec", List.of(
                new Candidate("agent", "agent-value", new BigDecimal("0.99"), T2),
                new Candidate("cloud_api", "cloud-value", new BigDecimal("0.50"), T1)),
                "cloud_api");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("cloud-value");
        assertThat(result.source()).isEqualTo("cloud_api");
        assertThat(result.confidence()).isEqualByComparingTo("0.50");
    }

    @Test
    void highest_confidence_wins_when_no_candidate_matches_the_authority() {
        ResolveResult result = resolver.resolve("owner_id", List.of(
                new Candidate("agent", "alice", new BigDecimal("0.90"), T1),
                new Candidate("import", "bob", new BigDecimal("0.60"), T2)),
                "manual");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("alice");
        assertThat(result.source()).isEqualTo("agent");
    }

    @Test
    void newest_observation_wins_when_confidence_is_tied() {
        ResolveResult result = resolver.resolve("owner_id", List.of(
                new Candidate("agent", "alice", new BigDecimal("0.80"), T1),
                new Candidate("import", "bob", new BigDecimal("0.80"), T2)),
                "manual");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("bob");
        assertThat(result.source()).isEqualTo("import");
    }

    @Test
    void tied_leaders_with_different_values_report_a_conflict() {
        ResolveResult result = resolver.resolve("owner_id", List.of(
                new Candidate("agent", "alice", new BigDecimal("0.80"), T2),
                new Candidate("import", "bob", new BigDecimal("0.80"), T2)),
                "manual");

        assertThat(result.conflict()).isTrue();
        assertThat(result.value()).isNull();
        assertThat(result.source()).isNull();
        assertThat(result.candidates()).hasSize(2);
    }

    @Test
    void tied_leaders_with_the_same_value_are_not_a_conflict() {
        ResolveResult result = resolver.resolve("owner_id", List.of(
                new Candidate("agent", "alice", new BigDecimal("0.80"), T2),
                new Candidate("import", "alice", new BigDecimal("0.80"), T2)),
                "manual");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("alice");
    }

    @Test
    void authority_matches_are_also_arbitrated_by_confidence_and_time() {
        ResolveResult result = resolver.resolve("spec", List.of(
                new Candidate("cloud_api", "older", new BigDecimal("0.70"), T1),
                new Candidate("cloud_api", "newer", new BigDecimal("0.70"), T2),
                new Candidate("agent", "ignored", new BigDecimal("0.99"), T2)),
                "cloud_api");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("newer");
        assertThat(result.source()).isEqualTo("cloud_api");
    }

    @Test
    void two_argument_overload_uses_confidence_without_authority() {
        ResolveResult result = resolver.resolve("spec", List.of(
                new Candidate("agent", "agent-value", new BigDecimal("0.99"), T1),
                new Candidate("cloud_api", "cloud-value", new BigDecimal("0.50"), T2)));

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("agent-value");
    }

    @Test
    void empty_candidate_list_resolves_to_nothing() {
        ResolveResult result = resolver.resolve("spec", List.of(), "cloud_api");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isNull();
        assertThat(result.candidates()).isEmpty();
    }

    @Test
    void candidate_without_confidence_defaults_to_full_confidence() {
        ResolveResult result = resolver.resolve("owner_id", List.of(
                new Candidate("agent", "alice", null, null),
                new Candidate("import", "bob", new BigDecimal("0.90"), T1)),
                "manual");

        assertThat(result.value()).isEqualTo("alice");
        assertThat(result.confidence()).isEqualByComparingTo("1.00");
    }

    @Test
    void candidate_without_timestamp_counts_as_the_oldest() {
        ResolveResult result = resolver.resolve("owner_id", List.of(
                new Candidate("agent", "alice", new BigDecimal("0.80"), null),
                new Candidate("import", "bob", new BigDecimal("0.80"), T1)),
                "manual");

        assertThat(result.value()).isEqualTo("bob");
        assertThat(result.source()).isEqualTo("import");
    }
}