package com.org.dos.support.ticket.service;

import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.ticket.dto.TicketCommentRequest;
import com.org.dos.support.ticket.dto.TicketCommentResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketComment;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketCommentRepository;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Service managing public comments & staff-only internal notes on tickets (FR-21, FR-36).
 * Handles requester-only IDOR guards, auto-resumption from PENDING_REQUESTER, first-response SLA capture,
 * audit logging, and notification dispatch.
 */
@Service
public class TicketCommentService {

    private static final Logger log = LoggerFactory.getLogger(TicketCommentService.class);

    private final TicketRepository ticketRepository;
    private final TicketCommentRepository commentRepository;
    private final UserRepository userRepository;
    private final UserContext userContext;
    private final TicketStateMachineService stateMachineService;
    private final SlaCalculationService slaCalculationService;
    private final AuditService auditService;
    private final NotificationService notificationService;

    @Autowired
    public TicketCommentService(
            TicketRepository ticketRepository,
            TicketCommentRepository commentRepository,
            UserRepository userRepository,
            UserContext userContext,
            @Lazy TicketStateMachineService stateMachineService,
            @Lazy SlaCalculationService slaCalculationService,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) NotificationService notificationService) {
        this.ticketRepository = ticketRepository;
        this.commentRepository = commentRepository;
        this.userRepository = userRepository;
        this.userContext = userContext;
        this.stateMachineService = stateMachineService;
        this.slaCalculationService = slaCalculationService;
        this.auditService = auditService;
        this.notificationService = notificationService;
    }

    @Transactional(readOnly = true)
    public List<TicketCommentResponse> getCommentsForTicket(Long ticketId) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        User actor = getCurrentUserEntity();
        boolean isStaff = isStaff(actor);

        if (!isStaff && !isTicketOwner(ticket, actor)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    "Access denied: requesters can only view comments on their own tickets");
        }

        List<TicketComment> comments = isStaff
                ? commentRepository.findByTicketIdOrderByCreatedAtAsc(ticketId)
                : commentRepository.findByTicketIdAndInternalFalseOrderByCreatedAtAsc(ticketId);

        return comments.stream()
                .map(TicketCommentResponse::fromEntity)
                .toList();
    }

    @Transactional
    public TicketCommentResponse addComment(Long ticketId, TicketCommentRequest request) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        User actor = getCurrentUserEntity();
        boolean isStaff = isStaff(actor);
        boolean isOwner = isTicketOwner(ticket, actor);

        if (!isStaff && !isOwner) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    "Access denied: you may not comment on another user's ticket");
        }

        if (!isStaff && request.isInternal()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    "Access denied: requesters cannot post internal notes");
        }

        TicketComment comment = new TicketComment(
                ticket,
                actor,
                request.commentText().trim(),
                request.isInternal()
        );
        comment = commentRepository.save(comment);

        // If requester replies while PENDING_REQUESTER, auto-transition to IN_PROGRESS and resume SLA clock
        if (ticket.getStatus() == TicketStatus.PENDING_REQUESTER && isOwner && !request.isInternal()) {
            stateMachineService.systemTransition(
                    ticket,
                    TicketStatus.IN_PROGRESS,
                    actor,
                    "USER",
                    "Requester replied to pending information request"
            );
            slaCalculationService.resumeSlaAfterRequesterReply(ticket);
        }

        // If staff adds a human response before firstRespondedAt is recorded, capture SLA first response
        if (isStaff && !request.isInternal() && !isOwner && ticket.getFirstRespondedAt() == null) {
            slaCalculationService.recordFirstResponse(ticket, actor);
        }

        if (auditService != null) {
            auditService.logEvent(
                    "TICKET",
                    ticket.getTicketNumber(),
                    "COMMENT_ADDED",
                    actor.getUsername(),
                    "USER",
                    actor.getRoles().toString(),
                    Map.of(
                            "commentId", comment.getId(),
                            "isInternal", comment.isInternal()
                    )
            );
        }

        if (notificationService != null && !request.isInternal()) {
            notificationService.notifyTicketEvent(
                    "TICKET_COMMENT_ADDED",
                    ticket,
                    "New comment on ticket " + ticket.getTicketNumber(),
                    actor.getFullName() + " commented on ticket " + ticket.getTicketNumber()
            );
        }

        log.info("Added {} comment [ID: {}] on ticket [{}] by [{}]",
                comment.isInternal() ? "internal" : "public",
                comment.getId(),
                ticket.getTicketNumber(),
                actor.getUsername());

        return TicketCommentResponse.fromEntity(comment);
    }

    private User getCurrentUserEntity() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "User not found"));
    }

    private boolean isStaff(User actor) {
        Set<Role> roles = actor.getRoles();
        return roles.contains(Role.ROLE_ADMINISTRATOR)
                || roles.contains(Role.ROLE_SUPPORT_AGENT)
                || roles.contains(Role.ROLE_RESOLVER);
    }

    private boolean isTicketOwner(Ticket ticket, User actor) {
        return ticket.getRequester() != null && Objects.equals(ticket.getRequester().getId(), actor.getId());
    }
}
