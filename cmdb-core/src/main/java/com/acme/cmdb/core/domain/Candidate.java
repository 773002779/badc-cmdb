package com.acme.cmdb.core.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One observed value of an attribute, as defined by the authority-resolution
 * algorithm of the API design (4.2): {@code {source, value, confidence, at}}.
 *
 * <p>Candidates are co-observations of the same reconciliation round (for
 * example the cloud API value and the Agent value of one host). A single-source
 * write contributes one candidate; the write service adds the currently stored
 * value as the baseline candidate.</p>
 *
 * @param source     observation source: cloud_api/agent/manual/import/api
 * @param value      observed value (may be {@code null} meaning "removed")
 * @param confidence 0..1, {@code null} is treated as 1.00
 * @param at         observation timestamp, {@code null} is treated as the epoch (oldest)
 */
public record Candidate(String source, Object value, BigDecimal confidence, Instant at) {

    public static final BigDecimal DEFAULT_CONFIDENCE = new BigDecimal("1.00");

    public static Candidate of(String source, Object value) {
        return new Candidate(source, value, DEFAULT_CONFIDENCE, Instant.now());
    }

    public BigDecimal effectiveConfidence() {
        return confidence == null ? DEFAULT_CONFIDENCE : confidence;
    }

    public Instant effectiveAt() {
        return at == null ? Instant.EPOCH : at;
    }

    /** JSON shape stored in {@code reconcile_conflict.candidates}. */
    public Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("source", source);
        json.put("value", value);
        json.put("confidence", effectiveConfidence());
        json.put("at", at == null ? null : at.toString());
        return json;
    }
}