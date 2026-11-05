package com.org.dos.support.ticket.service;

import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.service.AttachmentService;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.queue.service.JobQueueService;
import com.org.dos.support.ticket.dto.AttachmentResponse;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.dto.TicketSubmitRequest;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Service managing ticket lifecycle: submission, attachment processing, and retrieval.
 * Traceability: FR-01, FR-02, FR-03, FR-04, FR-28, NFR-04, NFR-14, NFR-16
 */
@Service
public class TicketService {

    private static final Logger log = LoggerFactory.getLogger(TicketService.class);
    private static final String TRIAGE_QUEUE = "queue:ticket:triage";

    private final TicketRepository ticketRepository;
    private final UserRepository userRepository;
    private final TicketNumberGenerator ticketNumberGenerator;
    private final AttachmentService attachmentService;
    private final JobQueueService jobQueueService;
    private final UserContext userContext;

    public TicketService(
            TicketRepository ticketRepository,
            UserRepository userRepository,
            TicketNumberGenerator ticketNumberGenerator,
            AttachmentService attachmentService,
            JobQueueService jobQueueService,
            UserContext userContext) {
        this.ticketRepository = ticketRepository;
        this.userRepository = userRepository;
        this.ticketNumberGenerator = ticketNumberGenerator;
        this.attachmentService = attachmentService;
        this.jobQueueService = jobQueueService;
        this.userContext = userContext;
    }

    /**
     * Submit a new ticket with optional visual attachments.
     * Auto-associates immutable requester attributes (FR-03), validates and stores attachments (FR-02, FR-27),
     * and dual-writes to the async triage queue (NFR-04, NFR-16).
     */
    @Transactional
    public TicketResponse submitTicket(TicketSubmitRequest request, MultipartFile[] attachments) {
        // 1. Resolve authenticated user snapshot (FR-03)
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required to submit ticket"));

        User requester = userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Requester account not found"));

        // 2. Generate unique immutable identifier (FR-04)
        String ticketNumber = ticketNumberGenerator.generateTicketNumber();

        // 3. Build Ticket entity with immutable requester snapshot (FR-03)
        Ticket ticket = new Ticket(
                ticketNumber,
                request.getTitle().trim(),
                request.getDescription().trim(),
                request.getSubmissionType(),
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName()
        );
        ticket.setCategory(request.getCategory());
        ticket.setAffectedService(request.getAffectedService());

        // Save ticket first to acquire primary key ID
        ticket = ticketRepository.save(ticket);
        log.info("Created ticket [{}] for requester [{}]", ticket.getTicketNumber(), requester.getUsername());

        // 4. Process and persist attachments (FR-02, FR-27, NFR-01)
        List<TicketAttachment> savedAttachments = List.of();
        if (attachments != null && attachments.length > 0) {
            savedAttachments = attachmentService.processAndStoreAttachments(ticket, attachments, requester);
            ticket = ticketRepository.save(ticket);
        }

        // 5. Dual-Write to Async Queue for AI Triage (NFR-04, NFR-16, FR-05)
        String jobId = "job:triage:" + ticket.getId() + ":" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> queuePayload = Map.of(
                "jobId", jobId,
                "ticketId", ticket.getId(),
                "ticketNumber", ticket.getTicketNumber(),
                "title", ticket.getTitle(),
                "description", ticket.getDescription(),
                "submissionType", ticket.getSubmissionType().name(),
                "requesterDepartment", ticket.getRequesterDepartment(),
                "requesterLocation", ticket.getRequesterLocation()
        );
        jobQueueService.enqueue(TRIAGE_QUEUE, jobId, queuePayload);

        // 6. Map and return immediate acknowledgement response (FR-28: p95 < 2s)
        List<AttachmentResponse> attachmentResponses = mapAttachments(savedAttachments);
        return TicketResponse.fromEntity(ticket, attachmentResponses);
    }

    @Transactional(readOnly = true)
    public TicketResponse getTicketById(Long id) {
        Ticket ticket = ticketRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found with id: " + id));
        validateTicketReadAccess(ticket);
        return TicketResponse.fromEntity(ticket, mapAttachments(ticket.getAttachments()));
    }

    @Transactional(readOnly = true)
    public TicketResponse getTicketByNumber(String ticketNumber) {
        Ticket ticket = ticketRepository.findByTicketNumber(ticketNumber)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketNumber));
        validateTicketReadAccess(ticket);
        return TicketResponse.fromEntity(ticket, mapAttachments(ticket.getAttachments()));
    }

    /**
     * Enforces that requesters may only view their own tickets.
     * Administrators, Support Agents, and Resolvers hold authorized staff visibility.
     * Traceability: F-06, Scope 4 (IDOR mitigation)
     */
    public void validateTicketReadAccess(Ticket ticket) {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));

        boolean isStaff = userContext.hasRole("ROLE_ADMINISTRATOR")
                || userContext.hasRole("ROLE_SUPPORT_AGENT")
                || userContext.hasRole("ROLE_RESOLVER");

        if (isStaff) {
            return;
        }

        Long currentUserId = principal.getId();
        boolean isOwner = ticket.getRequester() != null && Objects.equals(ticket.getRequester().getId(), currentUserId);

        if (!isOwner) {
            log.warn("IDOR attempt: User [{}] (ID: {}) denied access to ticket [{}] owned by [{}]",
                    principal.getUsername(), currentUserId, ticket.getTicketNumber(),
                    ticket.getRequester() != null ? ticket.getRequester().getUsername() : "unknown");
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Access denied: you can only view tickets you have submitted");
        }
    }

    @Transactional(readOnly = true)
    public Page<TicketResponse> getMyTickets(Pageable pageable) {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));

        return ticketRepository.findByRequesterIdOrderByCreatedAtDesc(principal.getId(), pageable)
                .map(t -> TicketResponse.fromEntity(t, mapAttachments(t.getAttachments())));
    }

    @Transactional(readOnly = true)
    public Page<TicketResponse> getTickets(TicketStatus status, Pageable pageable) {
        if (status != null) {
            return ticketRepository.findByStatusOrderByCreatedAtDesc(status, pageable)
                    .map(t -> TicketResponse.fromEntity(t, mapAttachments(t.getAttachments())));
        }
        return ticketRepository.findAll(pageable)
                .map(t -> TicketResponse.fromEntity(t, mapAttachments(t.getAttachments())));
    }

    public TicketResponse toResponse(Ticket ticket) {
        return TicketResponse.fromEntity(ticket, mapAttachments(ticket.getAttachments()));
    }

    public List<AttachmentResponse> mapAttachments(List<TicketAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return List.of();
        }
        return attachments.stream()
                .map(a -> AttachmentResponse.fromEntity(a, attachmentService.getDownloadUrl(a)))
                .toList();
    }
}
