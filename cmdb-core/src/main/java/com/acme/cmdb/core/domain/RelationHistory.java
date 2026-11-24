package com.acme.cmdb.core.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One row of {@code relation_history} (DB design section 4). */
public record RelationHistory(
        Long id,
        UUID relationId,
        String changeType,
        Map<String, Object> before,
        Map<String, Object> after,
        String operator,
        Instant createdAt) {

    public static final String CREATE = "create";
    public static final String EXPIRE = "expire";
    public static final String RESTORE = "restore";

    public static RelationHistory of(UUID relationId, String changeType, Map<String, Object> before,
                                     Map<String, Object> after, String operator, Instant at) {
        return new RelationHistory(null, relationId, changeType, before, after, operator,
                at == null ? Instant.now() : at);
    }
}