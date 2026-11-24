package com.acme.cmdb.core.app;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only aggregates for the overview page. All queries are deliberately
 * simple GROUP BYs over indexed columns; the page is not on the write path and
 * a stale-by-seconds snapshot is acceptable.
 */
@Service
public class DashboardService {

    private static final int TOP_TYPES = 8;

    private final JdbcTemplate jdbc;
    private final CiQueryService ciQueryService;

    public DashboardService(JdbcTemplate jdbc, CiQueryService ciQueryService) {
        this.jdbc = jdbc;
        this.ciQueryService = ciQueryService;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> overview() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("counts", jdbc.queryForMap("""
                SELECT (SELECT count(*) FROM ci WHERE deleted_at IS NULL) AS total_cis,
                       (SELECT count(*) FROM ci WHERE deleted_at IS NULL
                         AND updated_at > now() - interval '24 hours') AS updated_24h,
                       (SELECT count(*) FROM relation WHERE valid_to IS NULL) AS relations,
                       (SELECT count(*) FROM cloud_account WHERE status = 'active') AS cloud_accounts,
                       (SELECT coalesce(round(avg(quality_score)), 0) FROM ci
                         WHERE deleted_at IS NULL AND quality_score IS NOT NULL) AS avg_quality
                """));
        result.put("by_type", jdbc.queryForList("""
                SELECT t.code AS type, t.name, count(*) AS count
                  FROM ci c JOIN ci_type t ON t.id = c.type_id
                 WHERE c.deleted_at IS NULL
                 GROUP BY t.code, t.name
                 ORDER BY count(*) DESC, t.code
                 LIMIT ?
                """, TOP_TYPES));
        result.put("by_status", jdbc.queryForList("""
                SELECT status, count(*) AS count FROM ci WHERE deleted_at IS NULL
                 GROUP BY status ORDER BY count(*) DESC
                """));
        result.put("by_env", jdbc.queryForList("""
                SELECT coalesce(env, 'unknown') AS env, count(*) AS count
                  FROM ci WHERE deleted_at IS NULL
                 GROUP BY coalesce(env, 'unknown') ORDER BY count(*) DESC
                """));
        result.put("recent", ciQueryService.list(new CiQuery(List.of(), List.of(), null, null,
                null, Map.of(), null, null, null), new CursorPage(null, 8)).items().stream()
                .map(ci -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", ci.id());
                    item.put("type", ci.typeCode());
                    item.put("name", ci.name());
                    item.put("status", ci.status());
                    item.put("env", ci.env());
                    item.put("owner_id", ci.ownerId());
                    item.put("quality_score", ci.qualityScore());
                    item.put("updated_at", ci.updatedAt());
                    return item;
                }).toList());
        return result;
    }
}