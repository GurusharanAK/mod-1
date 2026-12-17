package com.org.dos.support.request;

import com.org.dos.support.enums.TicketPriority;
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
