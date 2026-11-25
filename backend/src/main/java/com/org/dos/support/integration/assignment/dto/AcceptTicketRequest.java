package com.org.dos.support.integration.assignment.dto;

import jakarta.validation.constraints.Size;

/**
 * Request DTO for explicitly accepting ownership of a ticket.
 * Traceability: FR-12, FR-13, NFR-14
 */
public record AcceptTicketRequest(
        Integer expectedVersion,
        @Size(max = 500, message = "Acceptance reason cannot exceed 500 characters")
        String reason
) {}
