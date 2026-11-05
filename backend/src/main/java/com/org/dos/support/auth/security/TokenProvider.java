package com.org.dos.support.auth.security;

import com.org.dos.support.auth.model.User;
import io.jsonwebtoken.Claims;

/**
 * TokenProvider interface isolating token generation and validation logic.
 * Enables seamless future migration to a corporate Identity Provider (IdP).
 * Traceability: FR-39, FR-42, OQ-16
 */
public interface TokenProvider {

    String generateAccessToken(User user);

    String generateRefreshToken();

    boolean validateToken(String token);

    String getUsernameFromToken(String token);

    Long getUserIdFromToken(String token);

    String getTokenId(String token);

    long getRemainingValidityMs(String token);

    Claims parseClaims(String token);
}
