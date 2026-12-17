package com.org.dos.support.response;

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
