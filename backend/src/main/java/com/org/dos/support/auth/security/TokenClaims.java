package com.org.dos.support.auth.security;

import java.time.Instant;
import java.util.List;

/**
 * Provider-agnostic JWT claims value object.
 * Traceability: FR-39, NFR-17, §3.2
 */
public record TokenClaims(
        String subject,
        Long userId,
        String jti,
        Instant issuedAt,
        Instant expiresAt,
        String employeeId,
        String fullName,
        String email,
        String department,
        List<String> roles
) {
}
