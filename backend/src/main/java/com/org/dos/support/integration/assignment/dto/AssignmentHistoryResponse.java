package com.org.dos.support.integration.assignment.dto;

import java.time.Instant;

public record AssignmentHistoryResponse(
        Long id,
        Long ticketId,
        String ticketNumber,
        String assignedTeam,
        String assignedUsername,
        String assignedByName,
        String reassignmentReason,
        Instant assignedAt
) {}
