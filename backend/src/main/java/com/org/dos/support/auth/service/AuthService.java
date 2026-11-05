package com.org.dos.support.auth.service;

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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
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
import java.util.Optional;

/**
 * Service managing user authentication, rotating refresh tokens, lockouts, and logout revocation.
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
            @Value("${dos.auth.refresh-token-expiration-ms:604800000}") long refreshTokenValidityMs,
            @Value("${dos.auth.max-failed-attempts:5}") int maxFailedAttempts,
            @Value("${dos.auth.lockout-duration-ms:900000}") long lockoutDurationMs) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.authenticationManager = authenticationManager;
        this.tokenProvider = tokenProvider;
        this.denylistService = denylistService;
        this.passwordEncoder = passwordEncoder;
        this.refreshTokenValidityMs = refreshTokenValidityMs;
        this.maxFailedAttempts = maxFailedAttempts;
        this.lockoutDurationMs = lockoutDurationMs;
    }

    @Transactional
    public AuthResult login(LoginRequest request) {
        User user = userRepository.findByUsername(request.getUsername())
                .or(() -> userRepository.findByEmail(request.getUsername()))
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));

        if (user.isLocked()) {
            log.warn("Login attempt on locked account: [{}] until [{}]", user.getUsername(), user.getLockoutUntil());
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED);
        }

        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.getUsername(), request.getPassword())
            );

            // Reset failed login counter on success
            user.setFailedLoginAttempts(0);
            user.setLockoutUntil(null);
            userRepository.save(user);

            return generateTokensForUser(user);

        } catch (BadCredentialsException ex) {
            handleFailedLogin(user);
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        } catch (LockedException ex) {
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED);
        }
    }

    @Transactional
    public AuthResult refreshAccessToken(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN, "Missing refresh token");
        }

        String tokenHash = hashToken(rawRefreshToken);
        RefreshToken token = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_TOKEN, "Invalid refresh token"));

        User user = token.getUser();

        // Detect refresh token reuse (FR-40: Rotation protection)
        if (token.isRevoked()) {
            log.warn("SECURITY ALERT: Refresh token reuse detected for user [{}]. Revoking all active tokens.", user.getUsername());
            refreshTokenRepository.revokeAllUserTokens(user, Instant.now());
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
                Instant.now().plusMillis(refreshTokenValidityMs)
        );
        refreshTokenRepository.save(newTokenEntity);

        String newAccessToken = tokenProvider.generateAccessToken(user);
        TokenResponse tokenResponse = new TokenResponse(newAccessToken, 900, UserProfileResponse.fromUser(user));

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

    private AuthResult generateTokensForUser(User user) {
        String accessToken = tokenProvider.generateAccessToken(user);
        String rawRefreshToken = tokenProvider.generateRefreshToken();
        String tokenHash = hashToken(rawRefreshToken);

        RefreshToken refreshToken = new RefreshToken(
                user,
                tokenHash,
                Instant.now().plusMillis(refreshTokenValidityMs)
        );
        refreshTokenRepository.save(refreshToken);

        TokenResponse tokenResponse = new TokenResponse(
                accessToken,
                900,
                UserProfileResponse.fromUser(user)
        );

        return new AuthResult(tokenResponse, rawRefreshToken);
    }

    private void handleFailedLogin(User user) {
        int attempts = user.getFailedLoginAttempts() + 1;
        user.setFailedLoginAttempts(attempts);

        if (attempts >= maxFailedAttempts) {
            user.setLockoutUntil(Instant.now().plusMillis(lockoutDurationMs));
            log.warn("User [{}] locked out after {} failed attempts", user.getUsername(), attempts);
        }

        userRepository.save(user);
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

    public record AuthResult(TokenResponse tokenResponse, String rawRefreshToken) {}
}
