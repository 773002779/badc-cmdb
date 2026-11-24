package com.acme.cmdb.security;

/**
 * Per-request identity and request metadata. The authentication filter sets it
 * before the handler runs and always clears it in a {@code finally} block, so
 * pooled request threads never leak one caller's identity to the next request.
 */
public final class UserContext {

    private static final ThreadLocal<Session> CURRENT = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(AuthPrincipal principal, String ip, String userAgent, String requestId) {
        CURRENT.set(new Session(principal, ip, userAgent, requestId));
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static AuthPrincipal principal() {
        Session session = CURRENT.get();
        return session == null ? null : session.principal();
    }

    /** Stable actor name for history/audit columns; never null. */
    public static String actor() {
        AuthPrincipal principal = principal();
        return principal == null ? "system" : principal.username();
    }

    public static String requestId() {
        Session session = CURRENT.get();
        return session == null ? null : session.requestId();
    }

    public static String ip() {
        Session session = CURRENT.get();
        return session == null ? null : session.ip();
    }

    public static String userAgent() {
        Session session = CURRENT.get();
        return session == null ? null : session.userAgent();
    }

    private record Session(AuthPrincipal principal, String ip, String userAgent, String requestId) {
    }
}