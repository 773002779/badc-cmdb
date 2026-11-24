package com.acme.cmdb.core.app;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Input of {@link RelationService#create(CreateRelationCmd)}. Relation props
 * carry protocol/port/effective-time details (API design 1.4) and are stored as
 * JSONB.
 */
public record CreateRelationCmd(
        String typeCode,
        UUID srcId,
        UUID dstId,
        String source,
        BigDecimal confidence,
        Map<String, Object> props,
        String operator,
        String requestId) {

    public CreateRelationCmd {
        props = props == null ? Map.of() : new LinkedHashMap<>(props);
    }

    public static CreateRelationCmd of(String typeCode, UUID srcId, UUID dstId, String source) {
        return new CreateRelationCmd(typeCode, srcId, dstId, source, null, Map.of(), null, null);
    }
}