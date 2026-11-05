package com.org.dos.support.auth.security;

/**
 * Service interface managing instant token revocation via denylist.
 * Guarantees immediate revocation (< 1 minute).
 * Traceability: FR-40, NFR-17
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
}
