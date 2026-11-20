package com.acme.cmdb.api.dto;

/**
 * Response body of {@code POST /api/v1/models/validate} when the payload is
 * valid. Invalid payloads are reported as {@code CMDB-4220} by the exception
 * handler instead.
 */
public record ValidateResponse(boolean valid, String typeCode) {
}