package com.org.dos.support.ticket.dto;

import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.triage.model.Department;

import java.time.Instant;
import java.util.List;

/**
 * Complete ticket representation returned by API endpoints.
 * Traceability: FR-01, FR-03, FR-04, FR-13, FR-28, §3.1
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
        Long departmentId,
        String departmentCode,
        String departmentName,
        String assignedTeam,
        Long assignedUserId,
        String assignedUserName,
        boolean slaAtRisk,
        boolean slaBreached,
        Instant responseDeadline,
        Instant resolutionDeadline,
        Instant firstRespondedAt,
        Instant resolvedAt,
        Instant closedAt,
        long slaPausedTotalSeconds,
        String resolutionSummary,
        String rootCauseCategory,
        String duplicateOfTicketNumber,
        List<AttachmentResponse> attachments,
        List<TicketCommentResponse> comments,
        List<IntegrationLinkSummaryResponse> integrationLinks,
        Instant createdAt,
        Instant updatedAt
) {
    public TicketResponse(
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
            Long assignedUserId,
            String assignedUserName,
            boolean slaAtRisk,
            boolean slaBreached,
            Instant responseDeadline,
            Instant resolutionDeadline,
            Instant firstRespondedAt,
            Instant resolvedAt,
            Instant closedAt,
            long slaPausedTotalSeconds,
            String resolutionSummary,
            String rootCauseCategory,
            String duplicateOfTicketNumber,
            List<AttachmentResponse> attachments,
            List<TicketCommentResponse> comments,
            List<IntegrationLinkSummaryResponse> integrationLinks,
            Instant createdAt,
            Instant updatedAt) {
        this(id, ticketNumber, version, title, description, submissionType, status, priority, category,
                affectedService, requester, null, null, null, assignedTeam, assignedUserId, assignedUserName,
                slaAtRisk, slaBreached, responseDeadline, resolutionDeadline, firstRespondedAt, resolvedAt,
                closedAt, slaPausedTotalSeconds, resolutionSummary, rootCauseCategory, duplicateOfTicketNumber,
                attachments, comments, integrationLinks, createdAt, updatedAt);
    }

    public static TicketResponse fromEntity(Ticket ticket, List<AttachmentResponse> attachments) {
        return fromEntity(ticket, attachments, List.of(), List.of(), null);
    }

    public static TicketResponse fromEntity(Ticket ticket, List<AttachmentResponse> attachments, Department department) {
        return fromEntity(ticket, attachments, List.of(), List.of(), department);
    }

    public static TicketResponse fromEntity(
            Ticket ticket,
            List<AttachmentResponse> attachments,
            List<TicketCommentResponse> comments,
            List<IntegrationLinkSummaryResponse> integrationLinks) {
        return fromEntity(ticket, attachments, comments, integrationLinks, null);
    }

    public static TicketResponse fromEntity(
            Ticket ticket,
            List<AttachmentResponse> attachments,
            List<TicketCommentResponse> comments,
            List<IntegrationLinkSummaryResponse> integrationLinks,
            Department department) {
        Long deptId = ticket.getDepartmentId();
        String deptCode = department != null ? department.getCode() : null;
        String deptName = department != null
                ? department.getName()
                : (deptId != null ? ticket.getAssignedTeam() : null);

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
                deptId,
                deptCode,
                deptName,
                ticket.getAssignedTeam(),
                ticket.getAssignedUser() != null ? ticket.getAssignedUser().getId() : null,
                ticket.getAssignedUserName(),
                ticket.isSlaAtRisk(),
                ticket.isSlaBreached(),
                ticket.getResponseDeadline(),
                ticket.getResolutionDeadline(),
                ticket.getFirstRespondedAt(),
                ticket.getResolvedAt(),
                ticket.getClosedAt(),
                ticket.getSlaPausedTotalSeconds(),
                ticket.getResolutionSummary(),
                ticket.getRootCauseCategory(),
                ticket.getDuplicateOfTicketNumber(),
                attachments != null ? attachments : List.of(),
                comments != null ? comments : List.of(),
                integrationLinks != null ? integrationLinks : List.of(),
                ticket.getCreatedAt(),
                ticket.getUpdatedAt()
        );
    }
}
