package com.acme.cmdb.common.error;

/**
 * Stable, wire-visible error codes of the CMDB platform.
 *
 * <p>The numeric suffix is the canonical identifier used by clients and logs;
 * the enum constant is only a programming convenience. HTTP status mapping is
 * intentionally kept in the web layer ({@code GlobalExceptionHandler}) so that
 * this shared module does not depend on Spring Web.</p>
 */
public enum ErrorCode {

    /** Malformed or semantically invalid request payload. */
    INVALID_REQUEST("CMDB-4001", "Invalid request"),
    /** Missing or expired credentials. */
    UNAUTHORIZED("CMDB-4010", "Unauthorized"),
    /** Caller is authenticated but not allowed to perform the operation. */
    FORBIDDEN("CMDB-4030", "Forbidden"),
    /** Referenced resource does not exist. */
    NOT_FOUND("CMDB-4040", "Resource not found"),
    /** Generic state conflict (concurrent modification, illegal state change). */
    CONFLICT("CMDB-4090", "Conflict"),
    /** A unique key is already taken (duplicate type code, duplicate relation type code). */
    DUPLICATE("CMDB-4091", "Duplicate value"),
    /** A precondition such as an optimistic-lock version does not hold. */
    PRECONDITION_FAILED("CMDB-4120", "Precondition failed"),
    /** Attribute payload violates the meta-model (required / type / enum / regex). */
    VALIDATION_FAILED("CMDB-4220", "Validation failed"),
    /** Unexpected server-side failure. */
    INTERNAL_ERROR("CMDB-5001", "Internal error"),
    /** A cloud API or collector dependency is unavailable; the run is deferred. */
    CLOUD_UNAVAILABLE("CMDB-5031", "Cloud provider unavailable"),
    /** The graph store is unavailable; topology degrades and rebuilds are deferred. */
    GRAPH_UNAVAILABLE("CMDB-5032", "Graph store unavailable");

    private final String code;
    private final String defaultMessage;

    ErrorCode(String code, String defaultMessage) {
        this.code = code;
        this.defaultMessage = defaultMessage;
    }

    public String code() {
        return code;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    @Override
    public String toString() {
        return code;
    }
}