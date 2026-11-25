package com.org.dos.support.admin.dto;

import jakarta.validation.constraints.NotBlank;

public record NotificationRuleRequest(
        @NotBlank(message = "Rule name is required")
        String ruleName,
        @NotBlank(message = "Event type is required")
        String eventType,
        @NotBlank(message = "Channel is required (EMAIL or WEBHOOK)")
        String channel,
        @NotBlank(message = "Recipient spec is required")
        String recipientSpec,
        Boolean active
) {}
