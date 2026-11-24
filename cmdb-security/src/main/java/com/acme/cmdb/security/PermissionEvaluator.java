package com.acme.cmdb.security;

import org.springframework.stereotype.Component;

/**
 * Permission checks used by the interceptor, the audit aspect and the field
 * masker (FR-SEC-02/03).
 *
 * <p>When security is disabled every check passes so a local/legacy deployment
 * behaves exactly as before Task 10; the field masker still hides sensitive
 * attributes because it consults {@link AuthPrincipal#has(String)} directly and
 * the anonymous principal holds no permission.</p>
 */
@Component
public class PermissionEvaluator {

    private final SecurityProperties properties;

    public PermissionEvaluator(SecurityProperties properties) {
        this.properties = properties;
    }

    public boolean isSecurityEnabled() {
        return properties.isEnabled();
    }

    public boolean hasPermission(AuthPrincipal principal, String permissionCode) {
        if (!properties.isEnabled()) {
            return true;
        }
        return principal != null && principal.authenticated() && principal.has(permissionCode);
    }

    public boolean hasPermission(String permissionCode) {
        return hasPermission(UserContext.principal(), permissionCode);
    }

    /**
     * Object-level check for service-scoped edits. A role without a scope is
     * global; a scoped role may only touch the services it owns.
     */
    public boolean canEditService(AuthPrincipal principal, long serviceId) {
        if (!hasPermission(principal, "ci:write")) {
            return false;
        }
        return principal.ownedServiceIds().isEmpty()
                || principal.ownedServiceIds().contains(serviceId);
    }
}