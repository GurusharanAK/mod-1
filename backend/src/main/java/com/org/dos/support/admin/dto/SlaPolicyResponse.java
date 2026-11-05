package com.org.dos.support.admin.dto;

public record SlaPolicyResponse(
        Long id,
        String policyName,
        String description,
        Long calendarId,
        boolean isDefault,
        boolean isActive
) {}
