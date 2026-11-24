package com.acme.cmdb.discovery.spi;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A candidate relation discovered during collection. Endpoints are identified
 * by unified type + provider resource id; {@code CollectService} resolves them
 * to the CIs written in the same run.
 */
public record RawRelation(
        String typeCode,
        String srcResourceType,
        String srcResourceId,
        String dstResourceType,
        String dstResourceId,
        Map<String, Object> props) {

    public RawRelation {
        props = props == null ? Map.of() : new LinkedHashMap<>(props);
    }

    public static RawRelation of(String typeCode, String srcType, String srcId, String dstType,
                                 String dstId) {
        return new RawRelation(typeCode, srcType, srcId, dstType, dstId, Map.of());
    }
}