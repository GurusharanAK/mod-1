package com.org.dos.support.integration.retry.dto;

import java.time.Instant;

public record FailedIntegrationResponse(
        Long id,
        Long ticketId,
        String ticketNumber,
        String systemType,
        String operation,
        String errorMessage,
        int attemptCount,
        int maxRetries,
        Instant nextRetryAt,
        boolean isResolved,
        Instant createdAt
) {}
