package com.acme.cmdb.security;

import com.acme.cmdb.common.audit.AuditEntry;
import com.acme.cmdb.common.audit.AuditSink;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Hash-chained audit persistence (Task 10).
 *
 * <p>Every entry is appended in its own transaction while holding a
 * transaction-scoped advisory lock, so concurrent writers cannot fork the
 * chain. {@link AuditSink} is invoked after the data transaction commits; this
 * writer therefore never joins the caller's transaction and never rolls it
 * back.</p>
 */
@Component
public class AuditWriter implements AuditSink {

    private static final String CHAIN_LOCK = "cmdb-audit-chain";

    private static final String COLUMNS = """
            id, actor, actor_type, action, object_type, object_id, before_json, after_json,
            ip, ua, request_id, hash_prev, hash_self, created_at
            """;

    private static final RowMapper<AuditRow> ROW_MAPPER = (rs, rowNum) -> new AuditRow(
            rs.getLong("id"),
            rs.getString("actor"),
            rs.getString("actor_type"),
            rs.getString("action"),
            rs.getString("object_type"),
            rs.getString("object_id"),
            rs.getString("before_json"),
            rs.getString("after_json"),
            rs.getString("ip"),
            rs.getString("ua"),
            rs.getString("request_id"),
            rs.getString("hash_prev"),
            rs.getString("hash_self"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public AuditWriter(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public void record(AuditEntry entry) {
        transaction.executeWithoutResult(status -> append(entry));
    }

    private void append(AuditEntry entry) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))", CHAIN_LOCK);

        String prev = jdbc.query("SELECT hash_self FROM audit_log ORDER BY id DESC LIMIT 1",
                (rs, rowNum) -> rs.getString(1)).stream().findFirst().orElse(null);

        String actor = blankToNull(entry.actor());
        if (actor == null) {
            actor = UserContext.actor();
        }
        String ip = entry.ip() == null ? UserContext.ip() : entry.ip();
        String ua = entry.ua() == null ? UserContext.userAgent() : entry.ua();
        String requestId = entry.requestId() == null ? UserContext.requestId() : entry.requestId();
        String before = AuditHasher.canonicalJson(entry.beforeJson());
        String after = AuditHasher.canonicalJson(entry.afterJson());
        Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String self = AuditHasher.hash(prev, actor, entry.action(), entry.objectType(),
                entry.objectId(), before, after, createdAt);

        jdbc.update("""
                INSERT INTO audit_log (actor, actor_type, action, object_type, object_id,
                                       before_json, after_json, ip, ua, request_id,
                                       hash_prev, hash_self, created_at)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, ?, ?, ?, ?, ?)
                """,
                actor, actorType(actor), entry.action(), entry.objectType(), entry.objectId(),
                before.isEmpty() ? null : before, after.isEmpty() ? null : after,
                ip, ua == null ? null : ua.substring(0, Math.min(ua.length(), 256)),
                requestId, prev, self, Timestamp.from(createdAt));
    }

    /** Newest first; {@code beforeId} is exclusive for cursor-style paging. */
    public List<AuditRow> list(int limit, Long beforeId) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        if (beforeId == null) {
            return jdbc.query("SELECT " + COLUMNS + " FROM audit_log ORDER BY id DESC LIMIT ?",
                    ROW_MAPPER, safeLimit);
        }
        return jdbc.query("SELECT " + COLUMNS + " FROM audit_log WHERE id < ? "
                + "ORDER BY id DESC LIMIT ?", ROW_MAPPER, beforeId, safeLimit);
    }

    public long count() {
        Long count = jdbc.queryForObject("SELECT count(*) FROM audit_log", Long.class);
        return count == null ? 0 : count;
    }

    /**
     * Re-computes the newest {@code limit} entries. One extra row is fetched so
     * the oldest checked entry's {@code hash_prev} link is verified too.
     */
    public ChainVerification verify(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 5_000));
        List<AuditRow> rows = new ArrayList<>(jdbc.query(
                "SELECT " + COLUMNS + " FROM audit_log ORDER BY id DESC LIMIT ?",
                ROW_MAPPER, safeLimit + 1));
        Collections.reverse(rows);
        int start = rows.size() > safeLimit ? rows.size() - safeLimit : 0;
        String prev = start > 0 ? rows.get(start - 1).hashSelf() : null;

        int checked = 0;
        for (int i = start; i < rows.size(); i++) {
            AuditRow row = rows.get(i);
            if (prev == null) {
                if (row.hashPrev() != null) {
                    return ChainVerification.broken(checked, row.id(), "hash_prev of the first entry");
                }
            } else if (!prev.equals(row.hashPrev())) {
                return ChainVerification.broken(checked, row.id(), "hash_prev link");
            }
            String expected = AuditHasher.hash(row.hashPrev(), row.actor(), row.action(),
                    row.objectType(), row.objectId(), row.beforeJson(), row.afterJson(),
                    row.createdAt());
            if (!expected.equals(row.hashSelf())) {
                return ChainVerification.broken(checked, row.id(), "hash_self");
            }
            prev = row.hashSelf();
            checked++;
        }
        return new ChainVerification(true, checked, rows.isEmpty() ? null : rows.get(rows.size() - 1).id(),
                null, null);
    }

    private static String actorType(String actor) {
        if (actor == null) {
            return "system";
        }
        return switch (actor) {
            case "system", "collector" -> "system";
            case "agent" -> "agent";
            default -> "user";
        };
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public record AuditRow(Long id, String actor, String actorType, String action,
                           String objectType, String objectId, String beforeJson,
                           String afterJson, String ip, String ua, String requestId,
                           String hashPrev, String hashSelf, Instant createdAt) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ChainVerification(boolean valid, int checked, Long lastId, Long brokenAt,
                                    String reason) {

        static ChainVerification broken(int checked, Long id, String reason) {
            return new ChainVerification(false, checked, null, id, reason);
        }
    }
}