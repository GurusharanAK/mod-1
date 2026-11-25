package com.org.dos.support.admin.dto;

import java.time.Instant;

public record NotificationRuleResponse(
        Long id,
        String ruleName,
        String eventType,
        String channel,
        String recipientSpec,
        boolean active,
        Instant createdAt
) {}
