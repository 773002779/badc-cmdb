package com.acme.cmdb.security;

import com.acme.cmdb.common.audit.AuditEntry;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;

/**
 * Username/password authentication with failed-attempt throttling.
 *
 * <p>Every attempt (success, failure, locked) is written to {@code login_log};
 * successes and failures also enter the hash-chained audit log. Throttling is a
 * sliding window over {@code login_log}, so it works across restarts and
 * multiple instances without extra state.</p>
 */
@Service
public class LoginService {

    private final RbacMapper rbacMapper;
    private final TokenService tokenService;
    private final SecurityProperties properties;
    private final AuditWriter auditWriter;

    public LoginService(RbacMapper rbacMapper, TokenService tokenService,
                        SecurityProperties properties, AuditWriter auditWriter) {
        this.rbacMapper = rbacMapper;
        this.tokenService = tokenService;
        this.properties = properties;
        this.auditWriter = auditWriter;
    }

    public LoginResult login(String username, String password) {
        String name = username == null ? "" : username.trim();
        if (name.isEmpty() || password == null || password.isEmpty()) {
            throw new CmdbException(ErrorCode.UNAUTHORIZED, "用户名和密码不能为空");
        }

        int failures = rbacMapper.recentFailures(name, properties.getLockMinutes());
        if (failures >= properties.getMaxFailedLogins()) {
            rbacMapper.logLogin(name, null, UserContext.ip(), UserContext.userAgent(),
                    "locked", "too many failed attempts");
            throw new CmdbException(ErrorCode.UNAUTHORIZED,
                    "账号已锁定，请 " + properties.getLockMinutes() + " 分钟后再试");
        }

        Optional<RbacMapper.UserRow> user = rbacMapper.findByUsername(name);
        if (user.isEmpty() || !PasswordHasher.matches(password, user.get().passwordHash())) {
            rbacMapper.logLogin(name, user.map(RbacMapper.UserRow::id).orElse(null),
                    UserContext.ip(), UserContext.userAgent(), "fail", "bad credentials");
            audit("auth.login_failed", name, user.map(u -> String.valueOf(u.id())).orElse(null));
            throw new CmdbException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
        }
        if (!user.get().active()) {
            rbacMapper.logLogin(name, user.get().id(), UserContext.ip(), UserContext.userAgent(),
                    "fail", "user disabled");
            audit("auth.login_failed", name, String.valueOf(user.get().id()));
            throw new CmdbException(ErrorCode.UNAUTHORIZED, "账号已停用");
        }

        Instant now = Instant.now();
        rbacMapper.touchLogin(user.get().id(), now);
        rbacMapper.logLogin(name, user.get().id(), UserContext.ip(), UserContext.userAgent(),
                "success", null);
        audit("auth.login", name, String.valueOf(user.get().id()));

        String token = tokenService.issue(user.get().id());
        return new LoginResult(token, now.plusSeconds(tokenService.ttlSeconds()),
                user.get().principal());
    }

    public void logout() {
        AuthPrincipal principal = UserContext.principal();
        if (principal != null && principal.authenticated()) {
            audit("auth.logout", principal.username(), String.valueOf(principal.userId()));
        }
    }

    private void audit(String action, String actor, String objectId) {
        try {
            auditWriter.record(new AuditEntry(actor, action, "app_user", objectId,
                    null, null, UserContext.requestId(), UserContext.ip(), UserContext.userAgent()));
        } catch (RuntimeException ignored) {
            // Authentication must not fail because the audit store is unavailable.
        }
    }

    public record LoginResult(String token, Instant expiresAt, AuthPrincipal principal) {
    }
}