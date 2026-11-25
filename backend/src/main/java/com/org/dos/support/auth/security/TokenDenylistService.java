package com.org.dos.support.auth.security;

import java.time.Instant;

/**
 * Service interface managing instant token revocation via denylist and per-user
 * {@code tokenRevokedBefore} watermarks.
 * Traceability: FR-40, NFR-17, §3.2
 */
public interface TokenDenylistService {

    /**
     * Revoke a token identified by its JTI for the remaining duration of its validity.
     */
    void revokeToken(String tokenId, long remainingValidityMs);

    /**
     * Check if a token identified by its JTI has been revoked.
     */
    boolean isRevoked(String tokenId);

    /**
     * Record a user-level revocation watermark so all JWTs issued at or before {@code revokedBefore} are rejected.
     */
    default void revokeUserTokensBefore(Long userId, Instant revokedBefore) {
    }

    /**
     * Check if a user's JWT issued at {@code issuedAt} is invalidated by a user-level revocation watermark.
     */
    default boolean isUserTokenRevoked(Long userId, Instant issuedAt) {
        return false;
    }
}
