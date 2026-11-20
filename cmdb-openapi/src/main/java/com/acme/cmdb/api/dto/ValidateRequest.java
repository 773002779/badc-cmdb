package com.acme.cmdb.api.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Request body of {@code POST /api/v1/models/validate}.
 */
public record ValidateRequest(String typeCode, Map<String, Object> attrs) {

    public ValidateRequest {
        // Map.copyOf would reject explicit JSON null values, which must instead
        // reach the required-attribute validation as "missing".
        attrs = attrs == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attrs));
    }
}