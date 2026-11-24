package com.acme.cmdb.api.dto;

/** Login payload; both fields are required. */
public record LoginRequest(String username, String password) {
}