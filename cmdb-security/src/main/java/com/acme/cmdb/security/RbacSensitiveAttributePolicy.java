package com.acme.cmdb.security;

import com.acme.cmdb.common.security.SensitiveAttributePolicy;
import org.springframework.stereotype.Component;

/**
 * Role-aware field policy (FR-SEC-03): only a caller holding
 * {@code ci:sensitive:read} sees sensitive attribute values. All other callers
 * receive the attribute removed and its code in {@code masked}.
 */
@Component
public class RbacSensitiveAttributePolicy implements SensitiveAttributePolicy {

    public static final String PERMISSION = "ci:sensitive:read";

    @Override
    public boolean canRead(String typeCode, String attributeCode) {
        AuthPrincipal principal = UserContext.principal();
        return principal != null && principal.authenticated() && principal.has(PERMISSION);
    }
}