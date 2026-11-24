package com.acme.cmdb.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code cmdb.security.*}. The defaults make local development work out of the
 * box; production must override {@code token-secret} (at least 32 bytes of
 * entropy) and the seeded development passwords.
 */
@ConfigurationProperties(prefix = "cmdb.security")
public class SecurityProperties {

    /** Master switch. When false the API behaves as before Task 10 (no auth). */
    private boolean enabled = true;
    /** HMAC key of the bearer token; replace per environment. */
    private String tokenSecret = "cmdb-dev-token-secret-change-me-0123456789abcdef";
    /** Token lifetime in seconds (default 8 hours). */
    private long tokenTtlSeconds = 28_800;
    /** Failed logins per username inside the lock window before locking. */
    private int maxFailedLogins = 5;
    /** Lock window in minutes. */
    private int lockMinutes = 15;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTokenSecret() {
        return tokenSecret;
    }

    public void setTokenSecret(String tokenSecret) {
        this.tokenSecret = tokenSecret;
    }

    public long getTokenTtlSeconds() {
        return tokenTtlSeconds;
    }

    public void setTokenTtlSeconds(long tokenTtlSeconds) {
        this.tokenTtlSeconds = tokenTtlSeconds;
    }

    public int getMaxFailedLogins() {
        return maxFailedLogins;
    }

    public void setMaxFailedLogins(int maxFailedLogins) {
        this.maxFailedLogins = maxFailedLogins;
    }

    public int getLockMinutes() {
        return lockMinutes;
    }

    public void setLockMinutes(int lockMinutes) {
        this.lockMinutes = lockMinutes;
    }
}