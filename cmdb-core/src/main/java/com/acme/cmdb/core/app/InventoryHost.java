package com.acme.cmdb.core.app;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** One inventory host row: a CI that can be reached over SSH/Ansible. */
public record InventoryHost(
        UUID id,
        String typeCode,
        String name,
        String status,
        String env,
        Long ownerId,
        Long orgUnitId,
        String ip,
        Map<String, Object> attrs,
        Map<String, String> tags) {

    public InventoryHost {
        attrs = attrs == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attrs));
        tags = tags == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(tags));
    }
}