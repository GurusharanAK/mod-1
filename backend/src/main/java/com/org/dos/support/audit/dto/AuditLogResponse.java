package com.org.dos.support.audit.dto;

import java.time.Instant;

public record AuditLogResponse(
        Long id,
        String entityType,
        String entityId,
        String action,
        String actorId,
        String actorType,
        String actorRole,
        String details,
        String previousHash,
        String currentHash,
        Instant createdAt
) {}
