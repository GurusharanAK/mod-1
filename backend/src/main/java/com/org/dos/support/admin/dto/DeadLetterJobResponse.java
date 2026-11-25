package com.org.dos.support.admin.dto;

import java.time.Instant;

public record DeadLetterJobResponse(
        Long id,
        String jobId,
        String queueName,
        String status,
        int retryCount,
        int maxRetries,
        String errorMessage,
        Instant createdAt,
        Instant updatedAt
) {}
