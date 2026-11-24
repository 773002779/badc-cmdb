package com.acme.cmdb.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Pure-function tests: token signing, password hashing and audit hashing. */
class SecurityCoreTest {

    private static final String ADMIN_HASH =
            "pbkdf2$120000$V9GbgrNxh8DHfvjp2gYQiQ==$49/jxb3b/hjoUccqRfpSPifTXr9BwhQc+JZAs2uujLo=";

    @Test
    void token_round_trip_and_tamper_detection() {
        SecurityProperties properties = new SecurityProperties();
        properties.setTokenSecret("unit-test-secret-0123456789abcdef");
        properties.setTokenTtlSeconds(60);
        TokenService tokens = new TokenService(properties);

        String token = tokens.issue(42);

        assertThat(tokens.verify(token)).hasValueSatisfying(claims ->
                assertThat(claims.userId()).isEqualTo(42));
        assertThat(tokens.verify(token + "x")).isEmpty();
        assertThat(tokens.verify("not-a-token")).isEmpty();
    }

    @Test
    void expired_token_is_rejected() {
        SecurityProperties properties = new SecurityProperties();
        properties.setTokenSecret("unit-test-secret-0123456789abcdef");
        properties.setTokenTtlSeconds(-1);
        TokenService tokens = new TokenService(properties);

        assertThat(tokens.verify(tokens.issue(1))).isEmpty();
    }

    @Test
    void seeded_password_hash_matches_documented_development_login() {
        assertThat(PasswordHasher.matches("admin123", ADMIN_HASH)).isTrue();
        assertThat(PasswordHasher.matches("wrong", ADMIN_HASH)).isFalse();
    }

    @Test
    void freshly_hashed_password_verifies_and_is_salted() {
        String first = PasswordHasher.hash("s3cret", 1_000);
        String second = PasswordHasher.hash("s3cret", 1_000);

        assertThat(first).isNotEqualTo(second);
        assertThat(PasswordHasher.matches("s3cret", first)).isTrue();
    }

    @Test
    void audit_hash_is_independent_of_json_key_order() {
        java.time.Instant at = java.time.Instant.parse("2026-10-19T10:00:00Z");
        String left = AuditHasher.hash(null, "admin", "ci.update", "ci", "id-1",
                "{\"a\":1,\"b\":{\"x\":2,\"y\":3}}", "{\"z\":1}", at);
        String right = AuditHasher.hash(null, "admin", "ci.update", "ci", "id-1",
                "{\"b\":{\"y\":3,\"x\":2},\"a\":1}", "{\"z\":1}", at);

        assertThat(left).isEqualTo(right).hasSize(64);
        assertThat(AuditHasher.hash("prev", "admin", "ci.update", "ci", "id-1",
                "{\"a\":1}", "{}", at)).isNotEqualTo(left);
    }
}