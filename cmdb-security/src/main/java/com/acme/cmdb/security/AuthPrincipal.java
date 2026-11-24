package com.acme.cmdb.security;

import java.util.Set;

/**
 * Authenticated caller of one request. Permissions are resolved from
 * {@code user_role -> role_permission -> permission} when the token is
 * validated, so a role change takes effect on the next request without
 * re-issuing tokens.
 *
 * <p>{@code ownedServiceIds} is the object-level scope stored in
 * {@code user_role.scope}; an empty set means the role is global.</p>
 */
public record AuthPrincipal(
        long userId,
        String username,
        String displayName,
        Set<String> roles,
        Set<String> permissions,
        Set<Long> ownedServiceIds,
        boolean authenticated) {

    /** Used when {@code cmdb.security.enabled=false}: no identity, no permissions. */
    public static final AuthPrincipal ANONYMOUS = new AuthPrincipal(0, "anonymous", "匿名",
            Set.of(), Set.of(), Set.of(), false);

    public AuthPrincipal {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
        ownedServiceIds = ownedServiceIds == null ? Set.of() : Set.copyOf(ownedServiceIds);
    }

    public boolean has(String permissionCode) {
        return permissions.contains("*") || permissions.contains(permissionCode);
    }
}