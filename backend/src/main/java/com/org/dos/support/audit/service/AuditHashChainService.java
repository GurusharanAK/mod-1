package com.org.dos.support.audit.service;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Service computing and validating cryptographic SHA-256 hash chains for audit records.
 * Traceability: FR-26, NFR-06, §7
 */
@Service
public class AuditHashChainService {

    public static final String GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000";
    private static final String DELIMITER = "||";

    /**
     * Computes SHA-256 hash for an audit entry according to specification formula:
     * Hn = SHA-256(Hn-1 || id || actor_id || actor_type || action || entity_type || entity_id || timestamp || details)
     */
    public String computeEntryHash(
            String previousHash,
            Long id,
            String actorId,
            String actorType,
            String action,
            String entityType,
            String entityId,
            Instant timestamp,
            String details) {

        String prev = (previousHash != null && !previousHash.isBlank()) ? previousHash : GENESIS_HASH;
        String idStr = id != null ? String.valueOf(id) : "0";
        String tsStr = timestamp != null ? String.valueOf(timestamp.toEpochMilli()) : "0";
        String detailsStr = details != null ? details.trim() : "{}";

        String rawContent = String.join(DELIMITER,
                prev,
                idStr,
                actorId != null ? actorId : "",
                actorType != null ? actorType : "",
                action != null ? action : "",
                entityType != null ? entityType : "",
                entityId != null ? entityId : "",
                tsStr,
                detailsStr
        );

        return sha256Hex(rawContent);
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
