package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.domain.OutboxEvent;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Repository for {@code outbox_event}, the transactional event table.
 *
 * <p>Rows are inserted in the same transaction as the CI change; the poller of
 * Task 5 consumes {@link #findPending(int)} and flips {@code status} to
 * {@code sent}.</p>
 */
@Repository
public class OutboxMapper {

    private static final String COLUMNS =
            "id, event_id, tenant_id, aggregate_type, aggregate_id, event_type, payload, status, "
                    + "retry_count, created_at, sent_at";

    private static final RowMapper<OutboxEvent> ROW_MAPPER = (rs, rowNum) -> new OutboxEvent(
            rs.getLong("id"),
            CiMapper.readUuid(rs, "event_id"),
            rs.getString("tenant_id"),
            rs.getString("aggregate_type"),
            rs.getString("aggregate_id"),
            rs.getString("event_type"),
            CiMapper.readAttrs(rs.getString("payload")),
            rs.getString("status"),
            rs.getInt("retry_count"),
            CiMapper.readInstant(rs, "created_at"),
            CiMapper.readInstant(rs, "sent_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public OutboxMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(OutboxEvent event) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("eventId", event.eventId().toString())
                .addValue("tenantId", event.tenantId())
                .addValue("aggregateType", event.aggregateType())
                .addValue("aggregateId", event.aggregateId())
                .addValue("eventType", event.eventType())
                .addValue("payload", CiMapper.writeJson(event.payload()))
                .addValue("status", event.status())
                .addValue("retryCount", event.retryCount())
                .addValue("createdAt", CiMapper.timestamp(event.createdAt()));

        jdbc.update("""
                INSERT INTO outbox_event (event_id, tenant_id, aggregate_type, aggregate_id,
                                          event_type, payload, status, retry_count, created_at)
                VALUES (CAST(:eventId AS uuid), :tenantId, :aggregateType, :aggregateId,
                        :eventType, CAST(:payload AS jsonb), :status, :retryCount, :createdAt)
                """, params);
    }

    public int countByAggregate(String aggregateId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE aggregate_id = :aggregateId",
                Map.of("aggregateId", aggregateId), Integer.class);
        return count == null ? 0 : count;
    }

    public int countByAggregateAndType(String aggregateId, String eventType) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("aggregateId", aggregateId)
                .addValue("eventType", eventType);
        Integer count = jdbc.queryForObject("SELECT count(*) FROM outbox_event "
                + "WHERE aggregate_id = :aggregateId AND event_type = :eventType", params,
                Integer.class);
        return count == null ? 0 : count;
    }

    public List<OutboxEvent> findPending(int limit) {
        return jdbc.query("SELECT " + COLUMNS + " FROM outbox_event "
                        + "WHERE status = 'pending' ORDER BY id LIMIT :limit",
                Map.of("limit", limit), ROW_MAPPER);
    }

    /** Marks a consumed event as sent; graph projection is idempotent. */
    public int markSent(UUID eventId) {
        return jdbc.update("""
                UPDATE outbox_event SET status = 'sent', sent_at = now()
                 WHERE event_id = CAST(:eventId AS uuid) AND status = 'pending'
                """, Map.of("eventId", eventId.toString()));
    }

    /**
     * Records a projection failure and leaves the event pending until
     * {@code maxRetries} is reached, then parks it as {@code failed} so one
     * poison event cannot block the queue forever. A graph rebuild covers the
     * parked rows.
     */
    public int recordFailure(UUID eventId, int maxRetries) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("eventId", eventId.toString())
                .addValue("maxRetries", Math.max(1, maxRetries));
        return jdbc.update("""
                UPDATE outbox_event
                   SET retry_count = retry_count + 1,
                       status = CASE WHEN retry_count + 1 >= :maxRetries
                                     THEN 'failed' ELSE 'pending' END
                 WHERE event_id = CAST(:eventId AS uuid) AND status = 'pending'
                """, params);
    }

    public int countPending() {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM outbox_event WHERE status = 'pending'",
                Map.of(), Integer.class);
        return count == null ? 0 : count;
    }

    public List<OutboxEvent> findByAggregate(String aggregateId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM outbox_event "
                        + "WHERE aggregate_id = :aggregateId ORDER BY id",
                Map.of("aggregateId", aggregateId), ROW_MAPPER);
    }
}