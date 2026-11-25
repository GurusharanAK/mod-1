package com.org.dos.support.auth;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.auth.security.TokenClaims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for JwtTokenProvider token generation, claims, and validation.
 * Traceability: FR-39, FR-40, NFR-17
 */
class JwtTokenProviderTest {

    private static final String SECRET = "c2VjdXJlX2p3dF9zZWNyZXRfa2V5X2Zvcl9kb3Nfc3VwcG9ydF9idWdfcmFpc2luZ19hcHBsaWNhdGlvbl8yMDI2IQ==";
    private JwtTokenProvider tokenProvider;
    private User testUser;

    @BeforeEach
    void setUp() {
        tokenProvider = new JwtTokenProvider(SECRET, 900000L); // 15 mins

        testUser = new User(
                "testuser",
                "hashedpassword",
                "EMP-999",
                "John Doe",
                "john.doe@dos.local",
                "IT Support",
                "Building A",
                "Jane Manager",
                "+1-555-0199",
                Set.of(Role.ROLE_SUPPORT_AGENT, Role.ROLE_REQUESTER)
        );
        testUser.setId(42L);
    }

    @Test
    @DisplayName("FR-39: Generate and validate access token with correct claims")
    void testGenerateAndValidateAccessToken() {
        String token = tokenProvider.generateAccessToken(testUser);

        assertNotNull(token);
        assertTrue(tokenProvider.validateToken(token));
        assertEquals("testuser", tokenProvider.getUsernameFromToken(token));
        assertEquals(42L, tokenProvider.getUserIdFromToken(token));

        TokenClaims claims = tokenProvider.parseClaims(token);
        assertEquals("EMP-999", claims.employeeId());
        assertEquals("John Doe", claims.fullName());
        assertEquals("john.doe@dos.local", claims.email());
        assertEquals("IT Support", claims.department());

        List<String> roles = claims.roles();
        assertNotNull(roles);
        assertTrue(roles.contains("ROLE_SUPPORT_AGENT"));
        assertTrue(roles.contains("ROLE_REQUESTER"));

        String jti = tokenProvider.getTokenId(token);
        assertNotNull(jti);
        assertFalse(jti.isBlank());
    }

    @Test
    @DisplayName("FR-40: Refresh token should be random, non-empty and unique")
    void testGenerateRefreshToken() {
        String ref1 = tokenProvider.generateRefreshToken();
        String ref2 = tokenProvider.generateRefreshToken();

        assertNotNull(ref1);
        assertNotNull(ref2);
        assertNotEquals(ref1, ref2);
        assertTrue(ref1.length() >= 32);
    }

    @Test
    @DisplayName("NFR-17: Expired token is rejected by validator")
    void testExpiredTokenValidation() {
        JwtTokenProvider shortLivedProvider = new JwtTokenProvider(SECRET, -1000L); // Already expired
        String expiredToken = shortLivedProvider.generateAccessToken(testUser);

        assertFalse(shortLivedProvider.validateToken(expiredToken));
    }

    @Test
    @DisplayName("NFR-01: Tampered token signature is rejected")
    void testTamperedTokenValidation() {
        String token = tokenProvider.generateAccessToken(testUser);
        String tamperedToken = token.substring(0, token.length() - 6) + "XXXXXX";

        assertFalse(tokenProvider.validateToken(tamperedToken));
    }

    @Test
    @DisplayName("SEC-01: Missing or blank JWT secret throws IllegalStateException")
    void testMissingJwtSecretThrowsException() {
        assertThrows(IllegalStateException.class, () -> new JwtTokenProvider("", 900000L));
        assertThrows(IllegalStateException.class, () -> new JwtTokenProvider(null, 900000L));
        assertThrows(IllegalStateException.class, () -> new JwtTokenProvider("   ", 900000L));
    }

    @Test
    @DisplayName("SEC-01: Short JWT secret (<256 bits) throws IllegalStateException")
    void testShortJwtSecretThrowsException() {
        // Base64 encoding of 16 bytes (128 bits)
        String shortSecret = java.util.Base64.getEncoder().encodeToString(new byte[16]);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new JwtTokenProvider(shortSecret, 900000L));
        assertTrue(ex.getMessage().contains("at least 256 bits"));
    }

    @Test
    @DisplayName("SEC-01: Production profile rejects known default dev secret")
    void testProdProfileRejectsDefaultDevSecret() {
        org.springframework.mock.env.MockEnvironment prodEnv = new org.springframework.mock.env.MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new JwtTokenProvider(SECRET, 900000L, prodEnv));
        assertTrue(ex.getMessage().contains("cannot use the default development/sample key"));
    }

    @Test
    @DisplayName("SEC-01: Production profile accepts custom 256-bit secret")
    void testProdProfileAcceptsCustomSecret() {
        org.springframework.mock.env.MockEnvironment prodEnv = new org.springframework.mock.env.MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        byte[] customBytes = new byte[32];
        new java.security.SecureRandom().nextBytes(customBytes);
        String customSecret = java.util.Base64.getEncoder().encodeToString(customBytes);

        JwtTokenProvider prodProvider = new JwtTokenProvider(customSecret, 900000L, prodEnv);
        String token = prodProvider.generateAccessToken(testUser);
        assertNotNull(token);
        assertTrue(prodProvider.validateToken(token));
    }
}
