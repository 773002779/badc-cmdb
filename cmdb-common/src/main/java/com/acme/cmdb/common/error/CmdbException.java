package com.acme.cmdb.common.error;

/**
 * Business exception carrying a stable {@link ErrorCode}.
 *
 * <p>{@link #code()} is the value that ends up in {@link ApiError#code()} and is
 * therefore part of the public API contract. {@link #details()} is an optional
 * machine-readable payload, for example the per-field errors produced by
 * meta-model validation.</p>
 */
public class CmdbException extends RuntimeException {

    private final String code;
    private final transient Object details;

    public CmdbException(ErrorCode errorCode, String message) {
        this(errorCode, message, null, null);
    }

    public CmdbException(ErrorCode errorCode, String message, Object details) {
        this(errorCode, message, details, null);
    }

    public CmdbException(ErrorCode errorCode, String message, Object details, Throwable cause) {
        super(message != null ? message : errorCode.defaultMessage(), cause);
        this.code = errorCode.code();
        this.details = details;
    }

    /** Stable error code, for example {@code CMDB-4220}. */
    public String code() {
        return code;
    }

    /** JavaBean alias so AssertJ / Jackson property extraction finds the code. */
    public String getCode() {
        return code;
    }

    public Object details() {
        return details;
    }

    public Object getDetails() {
        return details;
    }
}