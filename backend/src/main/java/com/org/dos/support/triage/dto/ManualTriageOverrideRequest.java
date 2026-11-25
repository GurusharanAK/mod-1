package com.org.dos.support.triage.dto;

import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Payload for support agent manual triage override.
 * Requires mandatory human justification.
 * Traceability: FR-10
 */
public record ManualTriageOverrideRequest(
        @NotNull(message = "Department ID is required")
        Long departmentId,

        @NotNull(message = "Priority is required")
        TicketPriority priority,

        String category,

        String affectedService,

        @NotBlank(message = "Override reason is mandatory for auditability (FR-10)")
        @Size(max = 500, message = "Override reason cannot exceed 500 characters")
        String overrideReason,

        TicketType submissionType
) {
    public ManualTriageOverrideRequest(
            Long departmentId,
            TicketPriority priority,
            String category,
            String affectedService,
            String overrideReason) {
        this(departmentId, priority, category, affectedService, overrideReason, null);
    }
}
