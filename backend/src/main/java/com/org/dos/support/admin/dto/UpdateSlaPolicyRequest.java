package com.org.dos.support.admin.dto;

import jakarta.validation.constraints.NotBlank;

public record UpdateSlaPolicyRequest(
        @NotBlank(message = "Policy name is required")
        String policyName,
        String description,
        Long calendarId,
        Boolean isDefault,
        Boolean isActive
) {}
