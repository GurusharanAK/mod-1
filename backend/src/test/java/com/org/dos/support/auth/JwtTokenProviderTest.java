package com.org.dos.support.auth;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.security.JwtTokenProvider;
import io.jsonwebtoken.Claims;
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

        Claims claims = tokenProvider.parseClaims(token);
        assertEquals("EMP-999", claims.get("employeeId"));
        assertEquals("John Doe", claims.get("fullName"));
        assertEquals("john.doe@dos.local", claims.get("email"));
        assertEquals("IT Support", claims.get("department"));

        @SuppressWarnings("unchecked")
        List<String> roles = claims.get("roles", List.class);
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
}
