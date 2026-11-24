package com.acme.cmdb.security;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Enforces {@link RequiresPermission} on handler methods. The authentication
 * filter has already established the principal; this interceptor only decides
 * whether the principal may invoke the handler.
 */
@Component
public class PermissionInterceptor implements HandlerInterceptor {

    private final PermissionEvaluator evaluator;

    public PermissionInterceptor(PermissionEvaluator evaluator) {
        this.evaluator = evaluator;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) {
        if (!evaluator.isSecurityEnabled() || !(handler instanceof HandlerMethod method)) {
            return true;
        }
        RequiresPermission required = method.getMethodAnnotation(RequiresPermission.class);
        if (required == null) {
            required = method.getBeanType().getAnnotation(RequiresPermission.class);
        }
        if (required == null) {
            return true;
        }
        AuthPrincipal principal = UserContext.principal();
        if (principal == null || !principal.authenticated()) {
            throw new CmdbException(ErrorCode.UNAUTHORIZED, "Authentication required");
        }
        if (!evaluator.hasPermission(principal, required.value())) {
            throw new CmdbException(ErrorCode.FORBIDDEN,
                    "Missing permission: " + required.value(),
                    java.util.Map.of("permission", required.value()));
        }
        return true;
    }
}