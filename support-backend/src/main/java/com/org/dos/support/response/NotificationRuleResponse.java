package com.org.dos.support.response;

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
