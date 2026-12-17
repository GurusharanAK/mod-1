package com.org.dos.support.controller.auth;

import com.org.dos.support.request.DevLoginRequest;
import com.org.dos.support.response.TokenResponse;
import com.org.dos.support.service.auth.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;

/**
 * Development-only role switcher endpoint for rapid end-to-end testing.
 * Automatically disabled in production profile.
 * Traceability: FR-42, F-10
 */
@RestController
@RequestMapping("/api/v1/auth")
@Profile("dev")
@ConditionalOnProperty(name = "dos.auth.dev-login-enabled", havingValue = "true", matchIfMissing = false)
@Tag(name = "Development Authentication", description = "Development-only role switcher for quick testing (FR-42)")
public class DevLoginController {

    private final AuthService authService;
    private final long refreshTokenValidityMs;
    private final boolean cookieSecure;
    private final String cookieSameSite;
    private final Environment environment;

    public DevLoginController(
            AuthService authService,
            @Value("${dos.auth.refresh-token-expiration-ms:604800000}") long refreshTokenValidityMs,
            @Value("${dos.auth.cookie-secure:false}") boolean cookieSecure,
            @Value("${dos.auth.cookie-same-site:Strict}") String cookieSameSite,
            Environment environment) {
        this.authService = authService;
        this.refreshTokenValidityMs = refreshTokenValidityMs;
        this.cookieSecure = cookieSecure;
        this.cookieSameSite = cookieSameSite;
        this.environment = environment;
    }

    @PostMapping("/dev-login")
    @Operation(summary = "Dev Login: authenticate immediately as a seeded role (REQUESTER, AGENT, RESOLVER, ADMIN)")
    public ResponseEntity<TokenResponse> devLogin(
            @Valid @RequestBody DevLoginRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse response) {
        AuthService.AuthResult result = authService.devLogin(request.getRole());

        ResponseCookie cookie = ResponseCookie.from("refreshToken", result.rawRefreshToken())
                .httpOnly(true)
                .secure(isSecure(httpRequest))
                .sameSite(cookieSameSite)
                .path("/api/v1/auth")
                .maxAge(refreshTokenValidityMs / 1000)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        ResponseCookie xsrfCookie = ResponseCookie.from("XSRF-TOKEN", java.util.UUID.randomUUID().toString())
                .httpOnly(false)
                .secure(isSecure(httpRequest))
                .sameSite(cookieSameSite)
                .path("/")
                .maxAge(refreshTokenValidityMs / 1000)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, xsrfCookie.toString());

        return ResponseEntity.ok(result.tokenResponse());
    }

    private boolean isSecure(HttpServletRequest request) {
        if (cookieSecure) {
            return true;
        }
        if (request != null) {
            if (request.isSecure()) {
                return true;
            }
            String proto = request.getHeader("X-Forwarded-Proto");
            if (proto != null && "https".equalsIgnoreCase(proto.trim())) {
                return true;
            }
        }
        return Arrays.asList(environment.getActiveProfiles()).contains("prod");
    }
}
