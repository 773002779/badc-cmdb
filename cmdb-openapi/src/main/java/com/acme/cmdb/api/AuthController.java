package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.LoginRequest;
import com.acme.cmdb.api.dto.LoginResponse;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.security.AuthPrincipal;
import com.acme.cmdb.security.LoginService;
import com.acme.cmdb.security.PermissionEvaluator;
import com.acme.cmdb.security.UserContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Authentication API. Login is public (the filter whitelists it); every other
 * identity operation requires the bearer token issued here.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final LoginService loginService;
    private final PermissionEvaluator permissionEvaluator;

    public AuthController(LoginService loginService, PermissionEvaluator permissionEvaluator) {
        this.loginService = loginService;
        this.permissionEvaluator = permissionEvaluator;
    }

    @PostMapping("/login")
    public LoginResponse login(@RequestBody LoginRequest request) {
        LoginService.LoginResult result = loginService.login(request.username(), request.password());
        return LoginResponse.of(result.token(), result.expiresAt(), result.principal());
    }

    @GetMapping("/me")
    public LoginResponse.UserView me() {
        AuthPrincipal principal = UserContext.principal();
        if (!permissionEvaluator.isSecurityEnabled()) {
            // Local/test mode: the SPA can run without a login screen, and every
            // API permission check is already bypassed by the evaluator.
            return new LoginResponse.UserView(0, "anonymous", "本地开发（安全已关闭）",
                    java.util.Set.of("admin"), java.util.Set.of("*"), java.util.Set.of(), true);
        }
        if (principal == null || !principal.authenticated()) {
            throw new CmdbException(ErrorCode.UNAUTHORIZED, "Not authenticated");
        }
        return LoginResponse.UserView.of(principal);
    }

    @PostMapping("/logout")
    public Map<String, Object> logout() {
        loginService.logout();
        return Map.of("ok", true);
    }
}