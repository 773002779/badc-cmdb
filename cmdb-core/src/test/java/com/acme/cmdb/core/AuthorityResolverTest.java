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
 * Unit tests of the revised authority-resolution rules (review round 1, item
 * I1): more than one distinct incoming value is always a conflict; a single
 * differing value is overwritten only when its source is the attribute
 * authority, is kept when the stored source is the authority, and otherwise
 * becomes a conflict that keeps the stored value.
 */
class AuthorityResolverTest {

    private static final Instant T1 = Instant.parse("2026-11-20T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-11-20T10:05:00Z");

    private final AuthorityResolver resolver = new AuthorityResolver();

    @Test
    void multiple_distinct_incoming_values_are_always_a_conflict() {
        ResolveResult result = resolver.resolve("conf_owner", List.of(
                candidate("agent", "alice", "0.80", T1),
                candidate("import", "bob", "0.99", T2)), null, "manual");

        assertThat(result.conflict()).isTrue();
        assertThat(result.value()).isNull();
        assertThat(result.candidates()).hasSize(2);
        assertThat(result.observations()).hasSize(2);
    }

    @Test
    void conflict_lists_incoming_observations_and_the_stored_value_last() {
        ResolveResult result = resolver.resolve("conf_owner", List.of(
                candidate("agent", "alice", "0.80", T1),
                candidate("import", "bob", "0.80", T1)),
                candidate("manual", "carol", "1.00", T1), "manual");

        assertThat(result.conflict()).isTrue();
        assertThat(result.candidates()).extracting(Candidate::source)
                .containsExactly("agent", "import", "manual");
        assertThat(result.candidates()).extracting(Candidate::value)
                .containsExactly("alice", "bob", "carol");
    }

    @Test
    void multiple_observations_with_the_same_value_are_not_a_conflict() {
        ResolveResult result = resolver.resolve("conf_owner", List.of(
                candidate("agent", "alice", "0.80", T1),
                candidate("import", "alice", "0.95", T2)), null, "manual");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("alice");
        assertThat(result.source()).isEqualTo("import");
        assertThat(result.confidence()).isEqualByComparingTo("0.95");
    }

    @Test
    void single_incoming_value_matching_the_stored_value_is_no_change() {
        ResolveResult result = resolver.resolve("conf_owner",
                List.of(candidate("agent", "alice", "0.90", T2)),
                candidate("manual", "alice", "1.00", T1), "manual");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("alice");
        assertThat(result.observations()).isEmpty();
    }

    @Test
    void incoming_value_wins_when_its_source_is_the_authority() {
        ResolveResult result = resolver.resolve("spec",
                List.of(candidate("cloud_api", "new", "0.50", T2)),
                candidate("agent", "old", "0.99", T1), "cloud_api");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("new");
        assertThat(result.source()).isEqualTo("cloud_api");
        assertThat(result.observations()).isEmpty();
    }

    @Test
    void stored_value_blocks_incoming_when_the_stored_source_is_the_authority() {
        ResolveResult result = resolver.resolve("spec",
                List.of(candidate("agent", "new", "0.99", T2)),
                candidate("cloud_api", "old", "0.50", T1), "cloud_api");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("old");
        assertThat(result.source()).isEqualTo("cloud_api");
        // Review I1-gap: the overridden observation is still recorded.
        assertThat(result.observations()).extracting(Candidate::value).containsExactly("new");
    }

    @Test
    void neither_authority_creates_a_conflict_and_keeps_the_stored_value() {
        ResolveResult result = resolver.resolve("conf_owner",
                List.of(candidate("agent", "bob", "0.99", T2)),
                candidate("import", "alice", "0.80", T1), "manual");

        assertThat(result.conflict()).isTrue();
        assertThat(result.value()).isNull();
        assertThat(result.candidates()).extracting(Candidate::value)
                .containsExactly("bob", "alice");
        assertThat(result.observations()).extracting(Candidate::value).containsExactly("bob");
    }

    @Test
    void single_incoming_value_without_stored_value_is_applied() {
        ResolveResult result = resolver.resolve("conf_owner",
                List.of(candidate("agent", "alice", "0.90", T1)), null, "manual");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("alice");
        assertThat(result.source()).isEqualTo("agent");
    }

    @Test
    void no_incoming_value_keeps_the_stored_value() {
        ResolveResult result = resolver.resolve("conf_owner", List.of(),
                candidate("manual", "alice", "1.00", T1), "manual");

        assertThat(result.conflict()).isFalse();
        assertThat(result.value()).isEqualTo("alice");
        assertThat(result.candidates()).hasSize(1);
    }

    @Test
    void two_argument_contract_detects_distinct_values() {
        ResolveResult conflict = resolver.resolve("spec", List.of(
                candidate("agent", "alice", "0.80", T1),
                candidate("import", "bob", "0.80", T1)));
        assertThat(conflict.conflict()).isTrue();
        assertThat(conflict.observations()).hasSize(2);

        ResolveResult applied = resolver.resolve("spec",
                List.of(candidate("agent", "alice", "0.80", T1)));
        assertThat(applied.conflict()).isFalse();
        assertThat(applied.value()).isEqualTo("alice");
    }

    private static Candidate candidate(String source, Object value, String confidence, Instant at) {
        return new Candidate(source, value, new BigDecimal(confidence), at);
    }
}