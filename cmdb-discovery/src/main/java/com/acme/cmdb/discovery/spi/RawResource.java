package com.acme.cmdb.discovery.spi;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One normalized cloud resource.
 *
 * <p>{@code resourceType} is the unified CI type code ({@code cloud_host},
 * {@code rds}, ...), not the provider-specific service name; the connector maps
 * provider types to the meta model. {@code resourceId} is the provider's stable
 * ID and never an IP address.</p>
 */
public record RawResource(
        String resourceType,
        String resourceId,
        String region,
        String account,
        String name,
        Map<String, Object> attrs,
        Map<String, String> tags,
        List<RawRelation> relations) {

    public RawResource {
        attrs = attrs == null ? Map.of() : new LinkedHashMap<>(attrs);
        tags = tags == null ? Map.of() : new LinkedHashMap<>(tags);
        relations = relations == null ? List.of() : List.copyOf(relations);
    }

    public static RawResource of(String resourceType, String resourceId, String region,
                                 String account, String name, Map<String, Object> attrs,
                                 Map<String, String> tags) {
        return new RawResource(resourceType, resourceId, region, account, name, attrs, tags,
                List.of());
    }

    public RawResource withRelations(List<RawRelation> newRelations) {
        return new RawResource(resourceType, resourceId, region, account, name, attrs, tags,
                newRelations);
    }
}