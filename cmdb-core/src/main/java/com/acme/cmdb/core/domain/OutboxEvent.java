package com.acme.cmdb.core.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One transactional outbox row ({@code outbox_event}).
 *
 * <p>Written in the same transaction as the CI change; a poller (Task 5)
 * publishes pending rows to Kafka / Webhook / the graph projector. The payload
 * of a CI event is
 * {@code {ciId, version, changes:[{field, before, after}], source}}.</p>
 */
public record OutboxEvent(
        Long id,
        UUID eventId,
        String tenantId,
        String aggregateType,
        String aggregateId,
        String eventType,
        Map<String, Object> payload,
        String status,
        int retryCount,
        Instant createdAt,
        Instant sentAt) {

    public static final String AGGREGATE_CI = "ci";
    public static final String AGGREGATE_RELATION = "relation";
    public static final String EVENT_CI_CREATED = "ci.created";
    public static final String EVENT_CI_UPDATED = "ci.updated";
    public static final String EVENT_RELATION_CREATED = "relation.created";
    public static final String EVENT_RELATION_EXPIRED = "relation.expired";
    public static final String STATUS_PENDING = "pending";

    public OutboxEvent {
        tenantId = tenantId == null ? Ci.DEFAULT_TENANT : tenantId;
        payload = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        status = status == null ? STATUS_PENDING : status;
    }

    public static OutboxEvent ciEvent(UUID ciId, String eventType, Map<String, Object> payload,
                                      Instant createdAt) {
        return ciEvent(ciId, Ci.DEFAULT_TENANT, eventType, payload, createdAt);
    }

    public static OutboxEvent ciEvent(UUID ciId, String tenantId, String eventType,
                                      Map<String, Object> payload, Instant createdAt) {
        return new OutboxEvent(null, UUID.randomUUID(), tenantId, AGGREGATE_CI, ciId.toString(),
                eventType, payload, STATUS_PENDING, 0, createdAt, null);
    }

    public static OutboxEvent relationEvent(UUID relationId, String eventType,
                                            Map<String, Object> payload, Instant createdAt) {
        return new OutboxEvent(null, UUID.randomUUID(), Ci.DEFAULT_TENANT, AGGREGATE_RELATION,
                relationId.toString(), eventType, payload, STATUS_PENDING, 0, createdAt, null);
    }
}