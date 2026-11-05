package com.org.dos.support.ticket.dto;

import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;

import java.time.Instant;
import java.util.List;

/**
 * Standard ticket representation returned by API endpoints.
 * Traceability: FR-01, FR-03, FR-04, FR-13, FR-28
 */
public record TicketResponse(
        Long id,
        String ticketNumber,
        Integer version,
        String title,
        String description,
        TicketType submissionType,
        TicketStatus status,
        TicketPriority priority,
        String category,
        String affectedService,
        RequesterInfoResponse requester,
        String assignedTeam,
        String assignedUserName,
        boolean isSlaAtRisk,
        boolean isSlaBreached,
        List<AttachmentResponse> attachments,
        Instant createdAt,
        Instant updatedAt
) {
    public static TicketResponse fromEntity(Ticket ticket, List<AttachmentResponse> attachments) {
        return new TicketResponse(
                ticket.getId(),
                ticket.getTicketNumber(),
                ticket.getVersion(),
                ticket.getTitle(),
                ticket.getDescription(),
                ticket.getSubmissionType(),
                ticket.getStatus(),
                ticket.getPriority(),
                ticket.getCategory(),
                ticket.getAffectedService(),
                RequesterInfoResponse.fromTicket(ticket),
                ticket.getAssignedTeam(),
                ticket.getAssignedUserName(),
                ticket.isSlaAtRisk(),
                ticket.isSlaBreached(),
                attachments != null ? attachments : List.of(),
                ticket.getCreatedAt(),
                ticket.getUpdatedAt()
        );
    }
}
