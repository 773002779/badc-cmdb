package com.acme.cmdb.api;

import com.acme.cmdb.common.error.ApiError;
import com.acme.cmdb.common.error.CmdbException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.UUID;

/**
 * Translates {@link CmdbException} into the public {@link ApiError} shape and
 * the HTTP status derived from the stable error code.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final String REQUEST_ID_HEADER = "X-Request-Id";

    @ExceptionHandler(CmdbException.class)
    public ResponseEntity<ApiError> handleCmdbException(CmdbException exception,
                                                        HttpServletRequest request) {
        String requestId = request.getHeader(REQUEST_ID_HEADER);
        if (requestId == null || requestId.isBlank()) {
            requestId = UUID.randomUUID().toString();
        }
        ApiError body = ApiError.of(exception.code(), exception.getMessage(),
                exception.details(), requestId);
        return ResponseEntity.status(httpStatusOf(exception.code())).body(body);
    }

    /**
     * HTTP mapping of the CMDB error code table. Anything that has no explicit
     * mapping is a server-side failure.
     */
    static HttpStatus httpStatusOf(String code) {
        if (code == null) {
            return HttpStatus.INTERNAL_SERVER_ERROR;
        }
        return switch (code) {
            case "CMDB-4090", "CMDB-4091" -> HttpStatus.CONFLICT;
            case "CMDB-4120" -> HttpStatus.PRECONDITION_FAILED;
            case "CMDB-4220" -> HttpStatus.UNPROCESSABLE_ENTITY;
            case "CMDB-4040" -> HttpStatus.NOT_FOUND;
            case "CMDB-4010" -> HttpStatus.UNAUTHORIZED;
            case "CMDB-4030" -> HttpStatus.FORBIDDEN;
            case "CMDB-5030", "CMDB-5031", "CMDB-5032" -> HttpStatus.SERVICE_UNAVAILABLE;
            case "CMDB-4001" -> HttpStatus.BAD_REQUEST;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }
}