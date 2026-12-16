package com.org.dos.support.integration.assignment.dto;

import com.org.dos.support.ticket.model.TicketPriority;
import jakarta.validation.constraints.NotBlank;

/**
 * Request payload for escalating a ticket due to SLA risk or operational bottleneck.
 * Traceability: FR-17, FR-16
 */
public record EscalateTicketRequest(
        @NotBlank(message = "Escalation reason is required")
        String escalationReason,
        TicketPriority newPriority,
        Integer expectedVersion
) {
    public EscalateTicketRequest(String escalationReason, TicketPriority newPriority) {
        this(escalationReason, newPriority, null);
    }
}
