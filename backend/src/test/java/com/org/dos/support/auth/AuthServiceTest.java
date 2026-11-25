package com.org.dos.support.auth;

import com.org.dos.support.auth.dto.LoginRequest;
import com.org.dos.support.auth.model.RefreshToken;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.TokenDenylistService;
import com.org.dos.support.auth.security.TokenProvider;
import com.org.dos.support.auth.service.AuthService;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for AuthService login, rotation, lockout, and revocation.
 * Traceability: FR-39, FR-40, NFR-17, OQ-17
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private AuthenticationManager authenticationManager;

    @Mock
    private TokenProvider tokenProvider;

    @Mock
    private TokenDenylistService denylistService;

    @Mock
    private PasswordEncoder passwordEncoder;

    private AuthService authService;
    private User testUser;

    @BeforeEach
    void setUp() {
        authService = new AuthService(
                userRepository,
                refreshTokenRepository,
                authenticationManager,
                tokenProvider,
                denylistService,
                passwordEncoder,
                604800000L, // 7 days
                5,          // 5 max failed attempts
                900000L     // 15 mins lockout
        );

        testUser = new User(
                "requester",
                "hashedPassword",
                "EMP-001",
                "Alice Requester",
                "requester@dos.local",
                "Engineering",
                "Building A",
                "John Lead",
                "+1-555-0101",
                Set.of(Role.ROLE_REQUESTER)
        );
        testUser.setId(1L);
    }

    @Test
    @DisplayName("FR-39: Successful login returns access token and refresh token")
    void testSuccessfulLogin() {
        when(userRepository.findByUsername("requester")).thenReturn(Optional.of(testUser));
        when(tokenProvider.generateAccessToken(testUser)).thenReturn("jwt.access.token");
        when(tokenProvider.generateRefreshToken()).thenReturn("raw-refresh-token-1234");

        AuthService.AuthResult result = authService.login(new LoginRequest("requester", "Password@123"));

        assertNotNull(result);
        assertEquals("jwt.access.token", result.tokenResponse().getAccessToken());
        assertEquals("raw-refresh-token-1234", result.rawRefreshToken());
        assertEquals("requester", result.tokenResponse().getUser().getUsername());

        verify(refreshTokenRepository, times(1)).save(any(RefreshToken.class));
        assertEquals(0, testUser.getFailedLoginAttempts());
    }

    @Test
    @DisplayName("OQ-17: Failed login increments counter and locks account on 5th attempt")
    void testFailedLoginLockout() {
        when(userRepository.findByUsername("requester")).thenReturn(Optional.of(testUser));
        doThrow(new BadCredentialsException("Bad credentials"))
                .when(authenticationManager).authenticate(any());

        // Attempts 1 to 4: increments counter
        for (int i = 1; i <= 4; i++) {
            assertThrows(BusinessException.class, () -> authService.login(new LoginRequest("requester", "wrong")));
            assertEquals(i, testUser.getFailedLoginAttempts());
            assertFalse(testUser.isLocked());
        }

        // 5th attempt: account locks
        assertThrows(BusinessException.class, () -> authService.login(new LoginRequest("requester", "wrong")));
        assertEquals(5, testUser.getFailedLoginAttempts());
        assertTrue(testUser.isLocked());

        // Subsequent attempt rejected as locked
        BusinessException ex = assertThrows(BusinessException.class, () -> authService.login(new LoginRequest("requester", "wrong")));
        assertEquals(ErrorCode.ACCOUNT_LOCKED, ex.getErrorCode());
    }

    @Test
    @DisplayName("FR-40: Refresh token rotation issues new token and revokes old")
    void testRefreshTokenRotation() {
        String rawToken = "current-refresh-token";
        String tokenHash = AuthService.hashToken(rawToken);

        RefreshToken currentToken = new RefreshToken(testUser, tokenHash, Instant.now().plusSeconds(3600));
        when(refreshTokenRepository.findByTokenHashForUpdate(tokenHash)).thenReturn(Optional.of(currentToken));
        when(tokenProvider.generateRefreshToken()).thenReturn("new-rotated-token");
        when(tokenProvider.generateAccessToken(testUser)).thenReturn("new-jwt-access-token");

        AuthService.AuthResult result = authService.refreshAccessToken(rawToken);

        assertNotNull(result);
        assertEquals("new-jwt-access-token", result.tokenResponse().getAccessToken());
        assertEquals("new-rotated-token", result.rawRefreshToken());

        assertTrue(currentToken.isRevoked());
        assertEquals(AuthService.hashToken("new-rotated-token"), currentToken.getReplacedByHash());
        verify(refreshTokenRepository, times(2)).save(any(RefreshToken.class));
    }

    @Test
    @DisplayName("FR-40: Refresh token reuse detection revokes all tokens for user")
    void testRefreshTokenReuseDetection() {
        String rawToken = "already-used-token";
        String tokenHash = AuthService.hashToken(rawToken);

        RefreshToken spentToken = new RefreshToken(testUser, tokenHash, Instant.now().plusSeconds(3600));
        spentToken.revoke("subsequent-token-hash");

        when(refreshTokenRepository.findByTokenHashForUpdate(tokenHash)).thenReturn(Optional.of(spentToken));

        BusinessException ex = assertThrows(BusinessException.class, () -> authService.refreshAccessToken(rawToken));
        assertEquals(ErrorCode.REFRESH_TOKEN_REUSED, ex.getErrorCode());

        verify(refreshTokenRepository, times(1)).revokeAllUserTokens(eq(testUser), any(Instant.class));
    }

    @Test
    @DisplayName("NFR-17: Logout revokes access token in denylist and revokes refresh token")
    void testLogoutRevocation() {
        String bearerToken = "Bearer sample.jwt.token";
        String rawRefreshToken = "refresh-token-xyz";
        String tokenHash = AuthService.hashToken(rawRefreshToken);

        RefreshToken tokenEntity = new RefreshToken(testUser, tokenHash, Instant.now().plusSeconds(3600));
        when(refreshTokenRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(tokenEntity));
        when(tokenProvider.validateToken("sample.jwt.token")).thenReturn(true);
        when(tokenProvider.getTokenId("sample.jwt.token")).thenReturn("jwt-id-999");
        when(tokenProvider.getRemainingValidityMs("sample.jwt.token")).thenReturn(300000L);

        authService.logout(bearerToken, rawRefreshToken);

        verify(denylistService, times(1)).revokeToken("jwt-id-999", 300000L);
        assertTrue(tokenEntity.isRevoked());
        verify(refreshTokenRepository, times(1)).save(tokenEntity);
    }
}
