package com.acme.cmdb.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Read/write access to the security tables. Kept deliberately small: the M1
 * RBAC model is role-based with an optional per-user service scope.
 */
@Repository
public class RbacMapper {

    private final JdbcTemplate jdbc;

    public RbacMapper(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UserRow> findByUsername(String username) {
        List<UserRow> rows = jdbc.query("""
                SELECT id, username, password_hash, display_name, status
                  FROM app_user WHERE username = ?
                """, (rs, rowNum) -> new UserRow(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("password_hash"),
                rs.getString("display_name"),
                rs.getString("status")), username);
        return rows.stream().findFirst().map(this::withAuthorization);
    }

    public Optional<UserRow> findById(long id) {
        List<UserRow> rows = jdbc.query("""
                SELECT id, username, password_hash, display_name, status
                  FROM app_user WHERE id = ?
                """, (rs, rowNum) -> new UserRow(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("password_hash"),
                rs.getString("display_name"),
                rs.getString("status")), id);
        return rows.stream().findFirst().map(this::withAuthorization);
    }

    private UserRow withAuthorization(UserRow user) {
        Set<String> roles = new LinkedHashSet<>(jdbc.queryForList("""
                SELECT r.code FROM user_role ur JOIN role r ON r.id = ur.role_id
                 WHERE ur.user_id = ? ORDER BY r.code
                """, String.class, user.id()));
        Set<String> permissions = new LinkedHashSet<>(jdbc.queryForList("""
                SELECT DISTINCT p.code
                  FROM user_role ur
                  JOIN role_permission rp ON rp.role_id = ur.role_id
                  JOIN permission p ON p.id = rp.permission_id
                 WHERE ur.user_id = ? ORDER BY p.code
                """, String.class, user.id()));
        Set<Long> ownedServiceIds = new LinkedHashSet<>(jdbc.queryForList("""
                SELECT value::bigint
                  FROM user_role ur
                  CROSS JOIN LATERAL jsonb_array_elements_text(
                       COALESCE(ur.scope -> 'owned_service_ids', '[]'::jsonb)) AS value
                 WHERE ur.user_id = ?
                """, Long.class, user.id()));
        return new UserRow(user.id(), user.username(), user.passwordHash(), user.displayName(),
                user.status(), roles, permissions, ownedServiceIds);
    }

    public void touchLogin(long userId, Instant at) {
        jdbc.update("UPDATE app_user SET last_login_at = ? WHERE id = ?",
                java.sql.Timestamp.from(at), userId);
    }

    public void logLogin(String username, Long userId, String ip, String userAgent,
                         String result, String reason) {
        jdbc.update("""
                INSERT INTO login_log (username, user_id, ip, ua, result, reason)
                VALUES (?, ?, ?, ?, ?, ?)
                """, username, userId, ip, truncate(userAgent, 256), result, truncate(reason, 128));
    }

    public int recentFailures(String username, int minutes) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM login_log
                 WHERE username = ? AND result = 'fail'
                   AND created_at > now() - make_interval(mins => ?)
                """, Integer.class, username, minutes);
        return count == null ? 0 : count;
    }

    public Optional<RoleRow> findRole(String code) {
        return jdbc.query("SELECT id, code, name, builtin FROM role WHERE code = ?",
                (rs, rowNum) -> new RoleRow(rs.getLong("id"), rs.getString("code"),
                        rs.getString("name"), rs.getBoolean("builtin")), code)
                .stream().findFirst();
    }

    public List<Map<String, Object>> listRolesWithPermissions() {
        return jdbc.queryForList("""
                SELECT r.code, r.name, r.builtin,
                       COALESCE(jsonb_agg(p.code ORDER BY p.code)
                                  FILTER (WHERE p.code IS NOT NULL), '[]'::jsonb) AS permissions
                  FROM role r
                  LEFT JOIN role_permission rp ON rp.role_id = r.id
                  LEFT JOIN permission p ON p.id = rp.permission_id
                 GROUP BY r.id, r.code, r.name, r.builtin
                 ORDER BY r.id
                """);
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    public record UserRow(long id, String username, String passwordHash, String displayName,
                          String status, Set<String> roles, Set<String> permissions,
                          Set<Long> ownedServiceIds) {

        public UserRow(long id, String username, String passwordHash, String displayName,
                       String status) {
            this(id, username, passwordHash, displayName, status, Set.of(), Set.of(), Set.of());
        }

        public boolean active() {
            return "active".equals(status);
        }

        public AuthPrincipal principal() {
            return new AuthPrincipal(id, username,
                    displayName == null ? username : displayName,
                    roles, permissions, ownedServiceIds, true);
        }
    }

    public record RoleRow(long id, String code, String name, boolean builtin) {
    }
}