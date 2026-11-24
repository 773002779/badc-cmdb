package com.acme.cmdb.discovery.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** {@code cmdb.discovery.*} settings. */
@Component
@ConfigurationProperties(prefix = "cmdb.discovery")
public class DiscoveryProperties {

    /** Base64 of a 32-byte AES key; dev default when unset. */
    private String credentialKey;
    /** HMAC key of the "test connection" token that gates account saving. */
    private String testTokenSecret = "cmdb-dev-test-token-secret-0123456789abcdef";
    /** How long a successful connection test stays valid for a save. */
    private long testTokenTtlSeconds = 600;
    /** When true, providers also perform a real network probe during the test. */
    private boolean liveProbe = false;
    private int liveProbeTimeoutSeconds = 5;

    public String getCredentialKey() {
        return credentialKey;
    }

    public void setCredentialKey(String credentialKey) {
        this.credentialKey = credentialKey;
    }

    public String getTestTokenSecret() {
        return testTokenSecret;
    }

    public void setTestTokenSecret(String testTokenSecret) {
        this.testTokenSecret = testTokenSecret;
    }

    public long getTestTokenTtlSeconds() {
        return testTokenTtlSeconds;
    }

    public void setTestTokenTtlSeconds(long testTokenTtlSeconds) {
        this.testTokenTtlSeconds = testTokenTtlSeconds;
    }

    public boolean isLiveProbe() {
        return liveProbe;
    }

    public void setLiveProbe(boolean liveProbe) {
        this.liveProbe = liveProbe;
    }

    public int getLiveProbeTimeoutSeconds() {
        return liveProbeTimeoutSeconds;
    }

    public void setLiveProbeTimeoutSeconds(int liveProbeTimeoutSeconds) {
        this.liveProbeTimeoutSeconds = liveProbeTimeoutSeconds;
    }
}