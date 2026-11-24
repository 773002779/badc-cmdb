package com.acme.cmdb.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Authenticates every {@code /api/**} request from the bearer token and puts the
 * principal into {@link UserContext}.
 *
 * <p>Static resources (the SPA shell, CSS, JS) and the login endpoint stay
 * public. When {@code cmdb.security.enabled=false} the filter installs the
 * anonymous principal, which keeps every authorization check permissive while
 * still masking sensitive attributes.</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthFilter extends OncePerRequestFilter {

    private static final String LOGIN_PATH = "/api/v1/auth/login";
    private static final String BEARER = "Bearer ";

    private final SecurityProperties properties;
    private final TokenService tokenService;
    private final RbacMapper rbacMapper;
    private final ObjectMapper objectMapper;

    public AuthFilter(SecurityProperties properties, TokenService tokenService,
                      RbacMapper rbacMapper, ObjectMapper objectMapper) {
        this.properties = properties;
        this.tokenService = tokenService;
        this.rbacMapper = rbacMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = path(request);
        String requestId = requestId(request);
        String ip = clientIp(request);
        String userAgent = request.getHeader("User-Agent");

        if (!path.startsWith("/api/") || LOGIN_PATH.equals(path)
                || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            if (path.startsWith("/api/")) {
                UserContext.set(AuthPrincipal.ANONYMOUS, ip, userAgent, requestId);
            }
            try {
                chain.doFilter(request, response);
            } finally {
                UserContext.clear();
            }
            return;
        }

        if (!properties.isEnabled()) {
            UserContext.set(AuthPrincipal.ANONYMOUS, ip, userAgent, requestId);
            try {
                chain.doFilter(request, response);
            } finally {
                UserContext.clear();
            }
            return;
        }

        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER)) {
            unauthorized(response, requestId, "Missing bearer token");
            return;
        }
        Optional<TokenService.Claims> claims = tokenService.verify(header.substring(BEARER.length()).trim());
        if (claims.isEmpty()) {
            unauthorized(response, requestId, "Invalid or expired token");
            return;
        }
        Optional<RbacMapper.UserRow> user = rbacMapper.findById(claims.get().userId());
        if (user.isEmpty() || !user.get().active()) {
            unauthorized(response, requestId, "User is disabled or missing");
            return;
        }

        UserContext.set(user.get().principal(), ip, userAgent, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            UserContext.clear();
        }
    }

    private void unauthorized(HttpServletResponse response, String requestId, String message)
            throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        objectMapper.writeValue(response.getWriter(), Map.of(
                "code", "CMDB-4010",
                "message", message,
                "details", Map.of(),
                "requestId", requestId));
    }

    private static String path(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        return context == null || context.isEmpty() ? uri : uri.substring(context.length());
    }

    private static String requestId(HttpServletRequest request) {
        String header = request.getHeader("X-Request-Id");
        return header == null || header.isBlank() ? UUID.randomUUID().toString() : header;
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return request.getRemoteAddr();
    }
}