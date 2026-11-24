package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Create/update payload of the manual CI write API.
 *
 * <p>{@code attrs} and {@code tags} are merge patches: a key with {@code null}
 * removes it. Unknown attribute codes are rejected by the meta-model with
 * {@code CMDB-4220}. {@code expected_version} is the optimistic-lock version
 * (the {@code If-Match} header is accepted as an alternative).</p>
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CiWriteRequest(
        String type,
        String uniqueKey,
        String name,
        Map<String, Object> attrs,
        Map<String, String> tags,
        List<String> lockAttrs,
        Long expectedVersion,
        String status,
        String env,
        Long ownerId,
        Long orgUnitId) {

    public CiWriteRequest {
        attrs = attrs == null ? new LinkedHashMap<>() : new LinkedHashMap<>(attrs);
        tags = tags == null ? new LinkedHashMap<>() : new LinkedHashMap<>(tags);
        lockAttrs = lockAttrs == null ? List.of() : List.copyOf(lockAttrs);
    }
}