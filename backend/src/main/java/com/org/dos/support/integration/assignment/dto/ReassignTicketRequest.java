package com.org.dos.support.integration.assignment.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Request payload for reassigning a ticket to a new department/team/user.
 * Traceability: FR-17
 */
public record ReassignTicketRequest(
        Long targetDepartmentId,
        String targetUsername,
        String assignedTeam,
        @NotBlank(message = "Reassignment reason is required")
        String reason
) {}
