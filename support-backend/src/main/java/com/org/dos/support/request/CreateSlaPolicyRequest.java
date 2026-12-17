package com.org.dos.support.request;

import com.org.dos.support.enums.TicketType;
import jakarta.validation.constraints.NotBlank;

import java.util.List;

public record CreateSlaPolicyRequest(
        @NotBlank(message = "Policy name is required")
        String policyName,
        String description,
        Long calendarId,
        Boolean isDefault,
        Boolean isActive,
        Long departmentId,
        TicketType submissionType,
        Integer priorityOrder,
        List<SlaPolicyTargetRequest> targets
) {}
