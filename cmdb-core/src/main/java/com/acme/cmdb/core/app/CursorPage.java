package com.acme.cmdb.core.app;

/**
 * Cursor pagination request: an opaque {@code cursor} (absent on the first
 * page) and the requested page size. Validation lives in
 * {@link CiQueryService}; the HTTP layer only parses the strings.
 */
public record CursorPage(String cursor, int pageSize) {

    public static CursorPage first(int pageSize) {
        return new CursorPage(null, pageSize);
    }
}