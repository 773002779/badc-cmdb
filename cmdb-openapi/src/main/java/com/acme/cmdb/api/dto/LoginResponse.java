package com.acme.cmdb.api.dto;

import com.acme.cmdb.security.AuthPrincipal;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.Set;

/** Successful login: bearer token + the identity the SPA renders. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record LoginResponse(String token, Instant expiresAt, UserView user) {

    public static LoginResponse of(String token, Instant expiresAt, AuthPrincipal principal) {
        return new LoginResponse(token, expiresAt, UserView.of(principal));
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record UserView(long id, String username, String displayName, Set<String> roles,
                           Set<String> permissions, Set<Long> ownedServiceIds,
                           boolean authenticated) {

        public static UserView of(AuthPrincipal principal) {
            return new UserView(principal.userId(), principal.username(),
                    principal.displayName(), principal.roles(), principal.permissions(),
                    principal.ownedServiceIds(), principal.authenticated());
        }
    }
}