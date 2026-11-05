package com.org.dos.support.integration.assignment.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.Instant;

/**
 * Webhook payload from external Assignment System.
 * Traceability: FR-11, FR-12
 */
public record AssignmentCallbackRequest(
        @NotBlank(message = "Ticket number is required")
        String ticketNumber,
        String assignedTeam,
        String assignedUsername,
        String note,
        Instant timestamp
) {}
