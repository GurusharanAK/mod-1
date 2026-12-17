package com.org.dos.support.response;

public record SlaPolicyResponse(
        Long id,
        String policyName,
        String description,
        Long calendarId,
        boolean isDefault,
        boolean isActive
) {}
