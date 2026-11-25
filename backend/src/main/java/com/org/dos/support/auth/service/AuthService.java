package com.org.dos.support.auth.service;

import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.common.metrics.SupportMetricsService;
import com.org.dos.support.auth.dto.LoginRequest;
import com.org.dos.support.auth.dto.TokenResponse;
import com.org.dos.support.auth.dto.UserProfileResponse;
import com.org.dos.support.auth.model.RefreshToken;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.TokenDenylistService;
import com.org.dos.support.auth.security.TokenProvider;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;

/**
 * Service managing user authentication, rotating refresh tokens, lockouts, and
 * logout revocation.
 * Traceability: FR-39, FR-40, FR-41, FR-42, NFR-17
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuthenticationManager authenticationManager;
    private final TokenProvider tokenProvider;
    private final TokenDenylistService denylistService;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final DynamicConfigService dynamicConfigService;

    @Autowired(required = false)
    private SupportMetricsService metricsService;

    private final long refreshTokenValidityMs;
    private final int maxFailedAttempts;
    private final long lockoutDurationMs;

    public AuthService(
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            AuthenticationManager authenticationManager,
            TokenProvider tokenProvider,
            TokenDenylistService denylistService,
            PasswordEncoder passwordEncoder,
            long refreshTokenValidityMs,
            int maxFailedAttempts,
            long lockoutDurationMs) {
        this(userRepository, refreshTokenRepository, authenticationManager, tokenProvider,
                denylistService, passwordEncoder, null, null, refreshTokenValidityMs, maxFailedAttempts, lockoutDurationMs);
    }

    public AuthService(
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            AuthenticationManager authenticationManager,
            TokenProvider tokenProvider,
            TokenDenylistService denylistService,
            PasswordEncoder passwordEncoder,
            AuditService auditService,
            long refreshTokenValidityMs,
            int maxFailedAttempts,
            long lockoutDurationMs) {
        this(userRepository, refreshTokenRepository, authenticationManager, tokenProvider,
                denylistService, passwordEncoder, auditService, null, refreshTokenValidityMs, maxFailedAttempts, lockoutDurationMs);
    }

    @Autowired
    public AuthService(
            UserRepository userRepository,
            RefreshTokenRepository refreshTokenRepository,
            AuthenticationManager authenticationManager,
            TokenProvider tokenProvider,
            TokenDenylistService denylistService,
            PasswordEncoder passwordEncoder,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) DynamicConfigService dynamicConfigService,
            @Value("${dos.auth.refresh-token-expiration-ms:604800000}") long refreshTokenValidityMs,
            @Value("${dos.auth.max-failed-attempts:5}") int maxFailedAttempts,
            @Value("${dos.auth.lockout-duration-ms:900000}") long lockoutDurationMs) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.authenticationManager = authenticationManager;
        this.tokenProvider = tokenProvider;
        this.denylistService = denylistService;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.dynamicConfigService = dynamicConfigService;
        this.refreshTokenValidityMs = refreshTokenValidityMs;
        this.maxFailedAttempts = maxFailedAttempts;
        this.lockoutDurationMs = lockoutDurationMs;
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public AuthResult login(LoginRequest request) {
        User user = userRepository.findByUsername(request.getUsername())
                .or(() -> userRepository.findByEmail(request.getUsername()))
                .orElseThrow(() -> {
                    // Constant-work dummy BCrypt check mitigates username enumeration timing side-channels
                    passwordEncoder.matches(request.getPassword() != null ? request.getPassword() : "",
                            "$2a$10$7EqJtq98hPqEX7fNZaFWoOHiH6fT7y4qA9F1D4ZQf4xX6m8hM7P2e");
                    recordSecurityAudit("USER", request.getUsername(), "LOGIN_FAILED", request.getUsername(), "USER",
                            null,
                            Map.of("reason", "unknown_user"));
                    return new BusinessException(ErrorCode.INVALID_CREDENTIALS);
                });

        if (!user.isActive()) {
            log.warn("Login attempt on inactive account: [{}]", user.getUsername());
            recordSecurityAudit("USER", String.valueOf(user.getId()), "LOGIN_REJECTED_INACTIVE", user.getUsername(),
                    "USER", null, Map.of());
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "User account is deactivated");
        }

        // Clear expired lockout counter automatically so the user starts a fresh window (P2 §3.1)
        if (user.getLockoutUntil() != null && !user.isLocked()) {
            userRepository.resetFailedLoginAttempts(user.getId());
            user.setFailedLoginAttempts(0);
            user.setLockoutUntil(null);
        }

        if (user.isLocked()) {
            log.warn("Login attempt on locked account: [{}] until [{}]", user.getUsername(), user.getLockoutUntil());
            recordSecurityAudit("USER", String.valueOf(user.getId()), "LOGIN_REJECTED_LOCKED", user.getUsername(),
                    "USER", null, Map.of());
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED);
        }

        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.getUsername(), request.getPassword()));

            // Reset failed login counter on success
            user.setFailedLoginAttempts(0);
            user.setLockoutUntil(null);
            userRepository.save(user);

            recordSecurityAudit("USER", String.valueOf(user.getId()), "LOGIN_SUCCESS", user.getUsername(), "USER",
                    user.getRoles().toString(), Map.of());
            return generateTokensForUser(user);

        } catch (BadCredentialsException ex) {
            handleFailedLogin(user);
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        } catch (DisabledException ex) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "User account is deactivated");
        } catch (LockedException ex) {
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED);
        }
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public AuthResult refreshAccessToken(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN, "Missing refresh token");
        }

        String tokenHash = hashToken(rawRefreshToken);
        RefreshToken token = refreshTokenRepository.findByTokenHashForUpdate(tokenHash)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_TOKEN, "Invalid refresh token"));

        User user = token.getUser();

        if (!user.isActive() || user.isLocked()) {
            log.warn("Refresh token attempt rejected for inactive/locked user [{}]", user.getUsername());
            recordSecurityAudit("USER", String.valueOf(user.getId()), "REFRESH_REJECTED_ACCOUNT_STATUS",
                    user.getUsername(), "USER", null, Map.of("active", user.isActive(), "locked", user.isLocked()));
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED, "Account is inactive or locked");
        }

        // Detect refresh token reuse (FR-40: Rotation protection)
        if (token.isRevoked()) {
            log.warn("SECURITY ALERT: Refresh token reuse detected for user [{}]. Revoking all active tokens.",
                    user.getUsername());
            Instant revokedAt = nextRevocationWatermark(user);
            refreshTokenRepository.revokeAllUserTokens(user, revokedAt);
            user.setTokenRevokedBefore(revokedAt);
            userRepository.save(user);
            denylistService.revokeUserTokensBefore(user.getId(), revokedAt);
            recordSecurityAudit("USER", String.valueOf(user.getId()), "REFRESH_TOKEN_REUSED",
                    user.getUsername(), "USER", null, Map.of("tokenId", token.getId() != null ? token.getId() : 0L));
            throw new BusinessException(ErrorCode.REFRESH_TOKEN_REUSED);
        }

        if (token.isExpired()) {
            token.revoke(null);
            refreshTokenRepository.save(token);
            throw new BusinessException(ErrorCode.REFRESH_TOKEN_EXPIRED);
        }

        // Generate new rotating tokens (FR-40)
        String newRawRefreshToken = tokenProvider.generateRefreshToken();
        String newHash = hashToken(newRawRefreshToken);

        token.revoke(newHash);
        refreshTokenRepository.save(token);

        RefreshToken newTokenEntity = new RefreshToken(
                user,
                newHash,
                Instant.now().plusMillis(refreshTokenValidityMs));
        refreshTokenRepository.save(newTokenEntity);

        String newAccessToken = tokenProvider.generateAccessToken(user);
        TokenResponse tokenResponse = new TokenResponse(newAccessToken, getExpiresInSeconds(),
                UserProfileResponse.fromUser(user));

        return new AuthResult(tokenResponse, newRawRefreshToken);
    }

    @Transactional
    public void logout(String accessToken, String rawRefreshToken) {
        if (accessToken != null && accessToken.startsWith("Bearer ")) {
            accessToken = accessToken.substring(7);
        }

        if (accessToken != null && tokenProvider.validateToken(accessToken)) {
            String tokenId = tokenProvider.getTokenId(accessToken);
            long remainingMs = tokenProvider.getRemainingValidityMs(accessToken);
            denylistService.revokeToken(tokenId, remainingMs);
            log.info("Access token [{}] revoked on logout", tokenId);
        }

        if (rawRefreshToken != null && !rawRefreshToken.isBlank()) {
            String tokenHash = hashToken(rawRefreshToken);
            refreshTokenRepository.findByTokenHash(tokenHash).ifPresent(token -> {
                token.revoke(null);
                refreshTokenRepository.save(token);
            });
        }
    }

    @Transactional
    public AuthResult devLogin(String roleName) {
        Role role;
        String normalized = roleName.toUpperCase().replace("ROLE_", "");
        if ("ADMIN".equals(normalized)) {
            normalized = "ADMINISTRATOR";
        } else if ("AGENT".equals(normalized)) {
            normalized = "SUPPORT_AGENT";
        }

        try {
            role = Role.valueOf("ROLE_" + normalized);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Unknown role: " + roleName);
        }

        Optional<User> userOpt = userRepository.findAll().stream()
                .filter(u -> u.getRoles().contains(role))
                .findFirst();

        if (userOpt.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS, "No seeded user found for role: " + role);
        }

        return generateTokensForUser(userOpt.get());
    }

    @Transactional
    public void changePassword(String username, String currentPassword, String newPassword) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found"));

        if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            recordSecurityAudit("USER", String.valueOf(user.getId()), "PASSWORD_CHANGE_FAILED",
                    username, "USER", null, Map.of("reason", "invalid_current_password"));
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS, "Current password is incorrect");
        }

        Instant revokedAt = nextRevocationWatermark(user);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setTokenRevokedBefore(revokedAt);
        userRepository.save(user);

        refreshTokenRepository.revokeAllUserTokens(user, revokedAt);
        denylistService.revokeUserTokensBefore(user.getId(), revokedAt);

        recordSecurityAudit("USER", String.valueOf(user.getId()), "PASSWORD_CHANGED",
                username, "USER", user.getRoles().toString(), Map.of("revokedBefore", revokedAt.toString()));
    }

    @Transactional
    public void revokeUserTokens(Long userId, String adminActor) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found: " + userId));

        Instant revokedAt = nextRevocationWatermark(user);
        user.setTokenRevokedBefore(revokedAt);
        userRepository.save(user);

        refreshTokenRepository.revokeAllUserTokens(user, revokedAt);
        denylistService.revokeUserTokensBefore(user.getId(), revokedAt);

        recordSecurityAudit("USER", String.valueOf(user.getId()), "ADMIN_REVOKE_TOKENS",
                adminActor, "USER", "ROLE_ADMINISTRATOR",
                Map.of("targetUsername", user.getUsername(), "revokedBefore", revokedAt.toString()));
    }

    /**
     * Computes a revocation watermark strictly covering whole-second JWT
     * {@code iat} values,
     * ensuring chained revocations within the same second invalidate recently
     * issued bumped tokens.
     */
    private Instant nextRevocationWatermark(User user) {
        Instant now = Instant.now();
        Instant existing = user.getTokenRevokedBefore();
        if (existing != null && now.getEpochSecond() <= existing.getEpochSecond() + 1) {
            return Instant.ofEpochSecond(existing.getEpochSecond() + 1);
        }
        return now;
    }

    private AuthResult generateTokensForUser(User user) {
        String accessToken = tokenProvider.generateAccessToken(user);
        String rawRefreshToken = tokenProvider.generateRefreshToken();
        String tokenHash = hashToken(rawRefreshToken);

        RefreshToken refreshToken = new RefreshToken(
                user,
                tokenHash,
                Instant.now().plusMillis(refreshTokenValidityMs));
        refreshTokenRepository.save(refreshToken);

        TokenResponse tokenResponse = new TokenResponse(
                accessToken,
                getExpiresInSeconds(),
                UserProfileResponse.fromUser(user));

        return new AuthResult(tokenResponse, rawRefreshToken);
    }

    private long getExpiresInSeconds() {
        return Math.max(1L, tokenProvider.getAccessTokenExpirationMs() / 1000L);
    }

    private void handleFailedLogin(User user) {
        int effectiveMaxAttempts = dynamicConfigService != null
                ? dynamicConfigService.getInt("auth.max-failed-attempts", maxFailedAttempts)
                : maxFailedAttempts;
        long defaultMinutes = Math.max(1L, lockoutDurationMs / 60_000L);
        long effectiveLockoutMs = dynamicConfigService != null
                ? dynamicConfigService.getLong("auth.lockout-minutes", defaultMinutes) * 60_000L
                : lockoutDurationMs;

        Instant lockoutCandidate = Instant.now().plusMillis(effectiveLockoutMs);
        int rowsUpdated = userRepository.incrementFailedLoginAttempts(
                user.getId(), effectiveMaxAttempts, lockoutCandidate);

        int attempts;
        if (rowsUpdated > 0) {
            User reloaded = userRepository.findById(user.getId()).orElse(user);
            attempts = reloaded.getFailedLoginAttempts();
            user.setFailedLoginAttempts(attempts);
            user.setLockoutUntil(reloaded.getLockoutUntil());
        } else {
            attempts = user.getFailedLoginAttempts() + 1;
            user.setFailedLoginAttempts(attempts);
            if (attempts >= effectiveMaxAttempts) {
                user.setLockoutUntil(lockoutCandidate);
            }
            userRepository.save(user);
        }

        if (attempts >= effectiveMaxAttempts) {
            if (metricsService != null) {
                metricsService.recordAuthLockout();
            }
            log.warn("User [{}] locked out after {} failed attempts", user.getUsername(), attempts);
            recordSecurityAudit("USER", String.valueOf(user.getId()), "ACCOUNT_LOCKED",
                    user.getUsername(), "USER", null, Map.of("failedAttempts", attempts));
        } else {
            recordSecurityAudit("USER", String.valueOf(user.getId()), "LOGIN_FAILED",
                    user.getUsername(), "USER", null, Map.of("failedAttempts", attempts));
        }
    }

    private void recordSecurityAudit(String entityType, String entityId, String action,
            String actorId, String actorType, String actorRole,
            Map<String, Object> details) {
        if (auditService != null) {
            auditService.logSecurityEvent(entityType, entityId, action, actorId, actorType, actorRole, details);
        }
    }

    public static String hashToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] encodedhash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(encodedhash);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 algorithm not available", e);
        }
    }

    public record AuthResult(TokenResponse tokenResponse, String rawRefreshToken) {
    }
}
