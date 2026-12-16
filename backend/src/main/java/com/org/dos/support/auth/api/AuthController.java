package com.org.dos.support.auth.api;

import com.org.dos.support.auth.dto.ChangePasswordRequest;
import com.org.dos.support.auth.dto.LoginRequest;
import com.org.dos.support.auth.dto.TokenResponse;
import com.org.dos.support.auth.dto.UserProfileResponse;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.auth.service.AuthService;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;

/**
 * REST controller for authentication, session renewal, and logout.
 * Enforces production Secure, HttpOnly, SameSite, and scoped path cookies (F-10).
 * Traceability: FR-39, FR-40, FR-41, NFR-17, F-10
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Endpoints for JWT login, refresh token rotation, and logout")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AuthService authService;
    private final UserContext userContext;
    private final long refreshTokenValidityMs;
    private final boolean cookieSecure;
    private final String cookieSameSite;
    private final Environment environment;

    public AuthController(
            AuthService authService,
            UserContext userContext,
            @Value("${dos.auth.refresh-token-expiration-ms:604800000}") long refreshTokenValidityMs,
            @Value("${dos.auth.cookie-secure:false}") boolean cookieSecure,
            @Value("${dos.auth.cookie-same-site:Strict}") String cookieSameSite,
            Environment environment) {
        this.authService = authService;
        this.userContext = userContext;
        this.refreshTokenValidityMs = refreshTokenValidityMs;
        this.cookieSecure = cookieSecure;
        this.cookieSameSite = cookieSameSite;
        this.environment = environment;
        if (environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod") && !cookieSecure) {
            log.warn("SECURITY WARNING: 'prod' profile is running with dos.auth.cookie-secure=false. "
                    + "Ensure HTTPS/TLS termination and COOKIE_SECURE=true in production deployments.");
        }
    }

    @PostMapping("/login")
    @Operation(summary = "Authenticate with credentials and issue tokens", description = "Returns access token in body and sets HttpOnly rotating refresh token cookie")
    public ResponseEntity<TokenResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse response) {
        AuthService.AuthResult result = authService.login(request);
        setRefreshTokenCookie(httpRequest, response, result.rawRefreshToken(), refreshTokenValidityMs / 1000);
        return ResponseEntity.ok(result.tokenResponse());
    }

    @PostMapping("/refresh")
    @Operation(summary = "Rotate refresh token and issue new access token", description = "Reads HttpOnly refresh cookie, issues new tokens, and rotates cookie")
    public ResponseEntity<TokenResponse> refresh(HttpServletRequest request, HttpServletResponse response) {
        String refreshToken = extractCookie(request, "refreshToken");
        if (refreshToken == null) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN, "Refresh token cookie missing");
        }

        AuthService.AuthResult result = authService.refreshAccessToken(refreshToken);
        setRefreshTokenCookie(request, response, result.rawRefreshToken(), refreshTokenValidityMs / 1000);
        return ResponseEntity.ok(result.tokenResponse());
    }

    @PostMapping("/logout")
    @Operation(summary = "Logout and revoke tokens", description = "Revokes refresh token in DB, adds access token to Redis denylist, and clears cookie")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        String refreshToken = extractCookie(request, "refreshToken");

        authService.logout(authHeader, refreshToken);
        clearRefreshTokenCookie(request, response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/change-password")
    @Operation(summary = "Change current user's password and revoke all active sessions")
    public ResponseEntity<Void> changePassword(
            @Valid @RequestBody ChangePasswordRequest changeRequest,
            HttpServletRequest request,
            HttpServletResponse response) {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Not authenticated"));

        authService.changePassword(principal.getUsername(), changeRequest.currentPassword(), changeRequest.newPassword());
        clearRefreshTokenCookie(request, response);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    @Operation(summary = "Get current authenticated user profile")
    public ResponseEntity<UserProfileResponse> getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Not authenticated"));

        UserProfileResponse response = new UserProfileResponse(
                principal.getId(),
                principal.getUsername(),
                principal.getEmployeeId(),
                principal.getFullName(),
                principal.getEmail(),
                principal.getDepartment(),
                principal.getLocation(),
                null,
                null,
                principal.getAuthorities().stream().map(a -> a.getAuthority()).collect(java.util.stream.Collectors.toSet())
        );

        return ResponseEntity.ok(response);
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
        return false;
    }

    private void setRefreshTokenCookie(HttpServletRequest request, HttpServletResponse response, String token, long maxAgeSeconds) {
        ResponseCookie cookie = ResponseCookie.from("refreshToken", token)
                .httpOnly(true)
                .secure(isSecure(request))
                .sameSite(cookieSameSite)
                .path("/api/v1/auth")
                .maxAge(maxAgeSeconds)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        ResponseCookie xsrfCookie = ResponseCookie.from("XSRF-TOKEN", java.util.UUID.randomUUID().toString())
                .httpOnly(false)
                .secure(isSecure(request))
                .sameSite(cookieSameSite)
                .path("/")
                .maxAge(maxAgeSeconds)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, xsrfCookie.toString());
    }

    private void clearRefreshTokenCookie(HttpServletRequest request, HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from("refreshToken", "")
                .httpOnly(true)
                .secure(isSecure(request))
                .sameSite(cookieSameSite)
                .path("/api/v1/auth")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());

        ResponseCookie xsrfCookie = ResponseCookie.from("XSRF-TOKEN", "")
                .httpOnly(false)
                .secure(isSecure(request))
                .sameSite(cookieSameSite)
                .path("/")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, xsrfCookie.toString());
    }

    private String extractCookie(HttpServletRequest request, String name) {
        if (request.getCookies() == null) return null;
        return Arrays.stream(request.getCookies())
                .filter(c -> name.equals(c.getName()))
                .map(Cookie::getValue)
                .findFirst()
                .orElse(null);
    }
}
