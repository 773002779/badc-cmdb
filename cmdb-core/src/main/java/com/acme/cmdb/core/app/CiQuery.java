package com.acme.cmdb.core.app;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Filters of {@code GET /api/v1/cis} (API design 1.1).
 *
 * <p>All filters are optional and combine with AND. {@code tags} is a
 * {@code key -> value} map with AND semantics: a CI must carry every entry.
 * {@code ip} matches any attribute value (private/public IP, VIP, address, ...)
 * so the same filter works for hosts, load balancers and data stores.</p>
 */
public record CiQuery(
        List<String> types,
        List<String> statuses,
        String env,
        Long ownerId,
        Long orgUnitId,
        Map<String, String> tags,
        String ip,
        String nameLike,
        Instant updatedSince) {

    public CiQuery {
        types = immutable(types);
        statuses = immutable(statuses);
        tags = tags == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(tags));
    }

    public static CiQuery empty() {
        return new CiQuery(List.of(), List.of(), null, null, null, Map.of(), null, null, null);
    }

    private static List<String> immutable(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>(values.size());
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                normalized.add(value.trim());
            }
        }
        return List.copyOf(normalized);
    }
}