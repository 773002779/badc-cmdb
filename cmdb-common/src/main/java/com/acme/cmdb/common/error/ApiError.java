package com.acme.cmdb.common.error;

import java.util.Objects;

/**
 * Wire shape of every CMDB API error response.
 *
 * @param code      stable error code such as {@code CMDB-4220}
 * @param message   human-readable summary
 * @param details   optional machine-readable payload (may be {@code null})
 * @param requestId correlation id echoed from {@code X-Request-Id} when present
 */
public record ApiError(String code, String message, Object details, String requestId) {

    public ApiError {
        Objects.requireNonNull(code, "code");
    }

    public static ApiError of(String code, String message, Object details, String requestId) {
        return new ApiError(code, message, details, requestId);
    }

    public static ApiError of(ErrorCode errorCode, String message, Object details, String requestId) {
        return new ApiError(errorCode.code(), message, details, requestId);
    }
}