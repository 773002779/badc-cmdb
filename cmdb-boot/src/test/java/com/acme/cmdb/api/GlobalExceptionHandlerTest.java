package com.acme.cmdb.api;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the HTTP mapping of the CMDB error code table. Task 3 relies on
 * {@code CMDB-4090} being a 409 for idempotency conflicts.
 */
class GlobalExceptionHandlerTest {

    @Test
    void maps_every_error_code_to_its_http_status() {
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-4001")).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-4030")).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-4040")).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-4090")).isEqualTo(HttpStatus.CONFLICT);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-4091")).isEqualTo(HttpStatus.CONFLICT);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-4120")).isEqualTo(HttpStatus.PRECONDITION_FAILED);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-4220")).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-5001")).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-5031")).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(GlobalExceptionHandler.httpStatusOf("CMDB-9999")).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(GlobalExceptionHandler.httpStatusOf(null)).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}