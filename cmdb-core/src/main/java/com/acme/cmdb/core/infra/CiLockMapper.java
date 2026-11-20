package com.acme.cmdb.core.infra;

import com.acme.cmdb.core.domain.CiLock;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Repository for {@code ci_lock}, the set of fields a human pinned.
 *
 * <p>Locking an already locked field refreshes {@code locked_by/locked_at}: the
 * most recent manual decision wins. Non-manual sources never reach this class
 * (the write service rejects {@code lockAttrs} for them).</p>
 */
@Repository
public class CiLockMapper {

    private final NamedParameterJdbcTemplate jdbc;

    public CiLockMapper(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Set<String> findAttrCodes(UUID ciId) {
        Set<String> codes = new LinkedHashSet<>();
        jdbc.query("SELECT attr_code FROM ci_lock WHERE ci_id = CAST(:ciId AS uuid) "
                        + "ORDER BY attr_code",
                Map.of("ciId", ciId.toString()),
                rs -> {
                    codes.add(rs.getString("attr_code"));
                });
        return codes;
    }

    public void lock(CiLock lock) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("ciId", lock.ciId().toString())
                .addValue("attrCode", lock.attrCode())
                .addValue("lockedBy", lock.lockedBy())
                .addValue("lockedAt", CiMapper.timestamp(lock.lockedAt()))
                .addValue("reason", lock.reason());
        jdbc.update("""
                INSERT INTO ci_lock (ci_id, attr_code, locked_by, locked_at, reason)
                VALUES (CAST(:ciId AS uuid), :attrCode, :lockedBy, :lockedAt, :reason)
                ON CONFLICT (ci_id, attr_code) DO UPDATE
                   SET locked_by = EXCLUDED.locked_by,
                       locked_at = EXCLUDED.locked_at,
                       reason    = EXCLUDED.reason
                """, params);
    }

    public int countByCi(UUID ciId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM ci_lock WHERE ci_id = CAST(:ciId AS uuid)",
                Map.of("ciId", ciId.toString()), Integer.class);
        return count == null ? 0 : count;
    }
}