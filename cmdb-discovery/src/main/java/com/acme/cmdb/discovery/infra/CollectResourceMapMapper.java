package com.acme.cmdb.discovery.infra;

import com.acme.cmdb.discovery.domain.CollectResourceMap;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Repository for {@code collect_resource_map} and the missing-round counter. */
@Repository
public class CollectResourceMapMapper {

    private static final String COLUMNS =
            "id, account_id, region, resource_type, resource_id, ci_id, state, miss_count, "
                    + "last_seen_at";

    private static final RowMapper<CollectResourceMap> ROW_MAPPER = (rs, rowNum) ->
            new CollectResourceMap(
                    rs.getLong("id"),
                    rs.getLong("account_id"),
                    rs.getString("region"),
                    rs.getString("resource_type"),
                    rs.getString("resource_id"),
                    rs.getObject("ci_id", UUID.class),
                    rs.getString("state"),
                    rs.getInt("miss_count"),
                    DiscoveryJson.instant(rs, "last_seen_at"));

    private final NamedParameterJdbcTemplate jdbc;

    public CollectResourceMapMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void upsertSeen(long accountId, String region, String resourceType, String resourceId,
                           UUID ciId, Instant seenAt) {
        jdbc.update("""
                        INSERT INTO collect_resource_map (account_id, region, resource_type,
                                                          resource_id, ci_id, state, miss_count,
                                                          last_seen_at)
                        VALUES (:accountId, :region, :resourceType, :resourceId,
                                CAST(:ciId AS uuid), 'present', 0, :seenAt)
                        ON CONFLICT (account_id, region, resource_type, resource_id)
                        DO UPDATE SET ci_id = EXCLUDED.ci_id,
                                      state = 'present',
                                      miss_count = 0,
                                      last_seen_at = EXCLUDED.last_seen_at
                        """,
                params(accountId, region, resourceType, resourceId)
                        .addValue("ciId", ciId.toString())
                        .addValue("seenAt", DiscoveryJson.timestamp(seenAt)));
    }

    public List<CollectResourceMap> findPresentByScope(long accountId, String region,
                                                        String resourceType) {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_resource_map "
                        + "WHERE account_id = :accountId AND region = :region "
                        + "AND resource_type = :resourceType AND state = 'present' ORDER BY id",
                new MapSqlParameterSource()
                        .addValue("accountId", accountId)
                        .addValue("region", region)
                        .addValue("resourceType", resourceType),
                ROW_MAPPER);
    }

    /** @return the new consecutive-miss counter */
    public int incrementMiss(long id) {
        Integer count = jdbc.queryForObject("UPDATE collect_resource_map "
                        + "SET miss_count = miss_count + 1 WHERE id = :id RETURNING miss_count",
                Map.of("id", id), Integer.class);
        return count == null ? 0 : count;
    }

    public void markMissing(long id) {
        jdbc.update("UPDATE collect_resource_map SET state = 'missing' WHERE id = :id",
                Map.of("id", id));
    }

    public Optional<CollectResourceMap> findByCi(UUID ciId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM collect_resource_map "
                        + "WHERE ci_id = CAST(:ciId AS uuid)",
                Map.of("ciId", ciId.toString()), ROW_MAPPER).stream().findFirst();
    }

    /** Removes the account's discovery bookkeeping; collected CIs are kept. */
    public int deleteByAccount(long accountId) {
        return jdbc.update("DELETE FROM collect_resource_map WHERE account_id = :accountId",
                Map.of("accountId", accountId));
    }

    public int countByScope(long accountId, String region, String resourceType) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM collect_resource_map "
                        + "WHERE account_id = :accountId AND region = :region "
                        + "AND resource_type = :resourceType",
                new MapSqlParameterSource()
                        .addValue("accountId", accountId)
                        .addValue("region", region)
                        .addValue("resourceType", resourceType),
                Integer.class);
        return count == null ? 0 : count;
    }

    private static MapSqlParameterSource params(long accountId, String region, String resourceType,
                                                String resourceId) {
        return new MapSqlParameterSource()
                .addValue("accountId", accountId)
                .addValue("region", region)
                .addValue("resourceType", resourceType)
                .addValue("resourceId", resourceId);
    }
}