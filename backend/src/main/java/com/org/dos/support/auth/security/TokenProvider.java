package com.org.dos.support.auth.security;

import com.org.dos.support.auth.model.User;

import java.time.Instant;

/**
 * Abstraction for JWT access/refresh token generation and validation.
 * Traceability: FR-39, FR-40, NFR-17, §3.2
 */
public interface TokenProvider {

    String generateAccessToken(User user);

    String generateRefreshToken();

    boolean validateToken(String token);

    String getUsernameFromToken(String token);

    Long getUserIdFromToken(String token);

    String getTokenId(String token);

    long getRemainingValidityMs(String token);

    default Instant getIssuedAt(String token) {
        return parseClaims(token).issuedAt();
    }

    default long getAccessTokenExpirationMs() {
        return 900000L;
    }

    TokenClaims parseClaims(String token);
}
