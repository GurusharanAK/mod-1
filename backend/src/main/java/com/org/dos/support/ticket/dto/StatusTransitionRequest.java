package com.org.dos.support.ticket.dto;

import com.org.dos.support.ticket.model.TicketStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Payload requesting a lifecycle status transition on a ticket.
 * Traceability: FR-13, FR-18, FR-19, FR-20, FR-32, FR-33, FR-34
 */
public record StatusTransitionRequest(
        @NotNull(message = "Target status is required")
        TicketStatus targetStatus,

        @Size(max = 500, message = "Reason cannot exceed 500 characters")
        String reason,

        // Required when transitioning to RESOLVED (FR-19)
        String resolutionSummary,

        // Required when transitioning to RESOLVED (FR-19)
        String rootCauseCategory,

        // Optional reference when transitioning to DUPLICATE (FR-34)
        String duplicateOfTicketNumber,

        // Optional optimistic locking version guard (NFR-14)
        Integer expectedVersion
) {
    public StatusTransitionRequest(
            TicketStatus targetStatus,
            String reason,
            String resolutionSummary,
            String rootCauseCategory,
            String duplicateOfTicketNumber) {
        this(targetStatus, reason, resolutionSummary, rootCauseCategory, duplicateOfTicketNumber, null);
    }
}
