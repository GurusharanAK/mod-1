package com.org.dos.support.ticket.statemachine;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.dto.TicketStatusHistoryResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketStatusHistory;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.ticket.service.TicketService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Service enforcing the strict 12-state ticket lifecycle state machine and RBAC transition rules.
 * Traceability: FR-13, FR-18, FR-19, FR-20, FR-32, FR-33, FR-34, §4
 */
@Service
public class TicketStateMachineService {

    private static final Logger log = LoggerFactory.getLogger(TicketStateMachineService.class);

    private final TicketRepository ticketRepository;
    private final TicketStatusHistoryRepository historyRepository;
    private final TicketService ticketService;

    // Transition matrix mapping source state to permitted destination states
    private static final Map<TicketStatus, Set<TicketStatus>> PERMITTED_TRANSITIONS = new EnumMap<>(TicketStatus.class);

    static {
        PERMITTED_TRANSITIONS.put(TicketStatus.NEW, Set.of(
                TicketStatus.TRIAGED, TicketStatus.MANUAL_TRIAGE, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.TRIAGED, Set.of(
                TicketStatus.ASSIGNED, TicketStatus.MANUAL_TRIAGE, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.MANUAL_TRIAGE, Set.of(
                TicketStatus.TRIAGED, TicketStatus.REJECTED, TicketStatus.DUPLICATE, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.ASSIGNED, Set.of(
                TicketStatus.IN_PROGRESS, TicketStatus.ASSIGNED, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.IN_PROGRESS, Set.of(
                TicketStatus.PENDING_REQUESTER, TicketStatus.RESOLVED, TicketStatus.CANCELLED, TicketStatus.ASSIGNED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.PENDING_REQUESTER, Set.of(
                TicketStatus.IN_PROGRESS, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.RESOLVED, Set.of(
                TicketStatus.CONFIRMED, TicketStatus.CLOSED, TicketStatus.REOPENED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.CONFIRMED, Set.of(
                TicketStatus.CLOSED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.CLOSED, Set.of(
                TicketStatus.REOPENED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.REOPENED, Set.of(
                TicketStatus.ASSIGNED, TicketStatus.IN_PROGRESS
        ));
        // Terminal states: CANCELLED, DUPLICATE, REJECTED have no further transitions
        PERMITTED_TRANSITIONS.put(TicketStatus.CANCELLED, Set.of());
        PERMITTED_TRANSITIONS.put(TicketStatus.DUPLICATE, Set.of());
        PERMITTED_TRANSITIONS.put(TicketStatus.REJECTED, Set.of());
    }

    public TicketStateMachineService(
            TicketRepository ticketRepository,
            TicketStatusHistoryRepository historyRepository,
            TicketService ticketService) {
        this.ticketRepository = ticketRepository;
        this.historyRepository = historyRepository;
        this.ticketService = ticketService;
    }

    /**
     * Executes a state transition after validating lifecycle permissions and business rules.
     */
    @Transactional
    public TicketResponse transitionTicket(Long ticketId, StatusTransitionRequest request, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        TicketStatus fromStatus = ticket.getStatus();
        TicketStatus toStatus = request.targetStatus();

        // 1. Validate State Transition Permitted in Matrix (FR-18, §4)
        Set<TicketStatus> allowedTargets = PERMITTED_TRANSITIONS.getOrDefault(fromStatus, Set.of());
        if (!allowedTargets.contains(toStatus)) {
            throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    String.format("Transition from status '%s' to '%s' is not permitted", fromStatus, toStatus));
        }

        // 2. Validate Role-Based Transition Permissions (FR-18)
        validateRolePermissions(ticket, fromStatus, toStatus, actor);

        Instant now = Instant.now();
        String reason = (request.reason() != null && !request.reason().isBlank())
                ? request.reason().trim()
                : "Transitioned from " + fromStatus + " to " + toStatus;

        // 3. Business Rule: Transition to RESOLVED (FR-19, FR-20, FR-32)
        if (toStatus == TicketStatus.RESOLVED) {
            if (request.resolutionSummary() == null || request.resolutionSummary().isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Resolution summary is mandatory when resolving a ticket (FR-19)");
            }
            if (request.rootCauseCategory() == null || request.rootCauseCategory().isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Root cause category is mandatory when resolving a ticket (FR-19)");
            }
            ticket.setResolutionSummary(request.resolutionSummary().trim());
            ticket.setRootCauseCategory(request.rootCauseCategory().trim());
            ticket.setResolver(actor);
            ticket.setResolvedAt(now);
            ticket.setReopenEligibleUntil(now.plus(Duration.ofDays(14))); // 14-day window (FR-32)
            ticket.setAutoClosureDeadline(now.plus(Duration.ofDays(5)));  // 5 business days (FR-20)
        }

        // 4. Business Rule: Transition to PENDING_REQUESTER pauses SLA clock (FR-33)
        if (toStatus == TicketStatus.PENDING_REQUESTER) {
            ticket.setSlaLastPausedAt(now);
            log.info("Ticket [{}] entered PENDING_REQUESTER. SLA clock paused at: {}", ticket.getTicketNumber(), now);
        }

        // 5. Business Rule: Resuming from PENDING_REQUESTER to IN_PROGRESS resumes SLA clock (FR-14, FR-33)
        if (fromStatus == TicketStatus.PENDING_REQUESTER && toStatus == TicketStatus.IN_PROGRESS) {
            if (ticket.getSlaLastPausedAt() != null) {
                long pauseSeconds = Duration.between(ticket.getSlaLastPausedAt(), now).toSeconds();
                ticket.setSlaPausedTotalSeconds(ticket.getSlaPausedTotalSeconds() + pauseSeconds);

                // Shift response and resolution deadlines forward by the pause duration
                if (ticket.getResponseDeadline() != null) {
                    ticket.setResponseDeadline(ticket.getResponseDeadline().plusSeconds(pauseSeconds));
                }
                if (ticket.getResolutionDeadline() != null) {
                    ticket.setResolutionDeadline(ticket.getResolutionDeadline().plusSeconds(pauseSeconds));
                }
                ticket.setSlaLastPausedAt(null);
                log.info("Ticket [{}] resumed to IN_PROGRESS. SLA clock resumed; accumulated pause: {}s",
                        ticket.getTicketNumber(), pauseSeconds);
            }
        }

        // 6. Business Rule: Reopening within 14-day window (FR-32)
        if (toStatus == TicketStatus.REOPENED) {
            if (ticket.getReopenEligibleUntil() != null && now.isAfter(ticket.getReopenEligibleUntil())) {
                throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "14-day reopen eligibility window has expired. Please submit a new ticket (FR-32)");
            }
        }

        // 7. Business Rule: Cancellation / Rejection / Duplicate (FR-34)
        if (toStatus == TicketStatus.CANCELLED || toStatus == TicketStatus.REJECTED || toStatus == TicketStatus.DUPLICATE) {
            if (request.reason() == null || request.reason().isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "Mandatory justification reason required when cancelling, rejecting, or marking duplicate (FR-34)");
            }
            ticket.setCancellationReason(reason);
        }

        // 8. Update Ticket Status
        ticket.setStatus(toStatus);
        ticket = ticketRepository.save(ticket);

        // 9. Persist Immutable Status History Record (FR-13)
        TicketStatusHistory history = new TicketStatusHistory(
                ticket,
                fromStatus,
                toStatus,
                actor,
                "USER",
                reason
        );
        historyRepository.save(history);

        log.info("Ticket [{}] transitioned from [{}] to [{}] by [{}] ({})",
                ticket.getTicketNumber(), fromStatus, toStatus, actor.getUsername(), reason);

        return ticketService.toResponse(ticket);
    }

    /**
     * Retrieves chronological status transition history for a ticket (FR-13).
     * Enforces ownership authorization checks to prevent IDOR access by requesters (F-06).
     * Throws TICKET_NOT_FOUND if the ticket does not exist.
     */
    @Transactional(readOnly = true)
    public List<TicketStatusHistoryResponse> getTicketHistory(Long ticketId, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        if (actor != null) {
            Set<Role> roles = actor.getRoles();
            boolean isStaff = roles.contains(Role.ROLE_ADMINISTRATOR)
                    || roles.contains(Role.ROLE_SUPPORT_AGENT)
                    || roles.contains(Role.ROLE_RESOLVER);

            if (!isStaff) {
                if (ticket.getRequester() == null || !Objects.equals(ticket.getRequester().getId(), actor.getId())) {
                    log.warn("IDOR attempt: Requester [{}] denied access to history for ticket [{}] owned by [{}]",
                            actor.getUsername(), ticket.getTicketNumber(),
                            ticket.getRequester() != null ? ticket.getRequester().getUsername() : "unknown");
                    throw new BusinessException(ErrorCode.ACCESS_DENIED, "Access denied: you can only view history for your own tickets");
                }
            }
        }

        return historyRepository.findByTicketIdOrderByCreatedAtAsc(ticketId)
                .stream()
                .map(TicketStatusHistoryResponse::fromEntity)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<TicketStatusHistoryResponse> getTicketHistory(Long ticketId) {
        return getTicketHistory(ticketId, null);
    }

    private void validateRolePermissions(Ticket ticket, TicketStatus fromStatus, TicketStatus toStatus, User actor) {
        Set<Role> roles = actor.getRoles();

        if (roles.contains(Role.ROLE_ADMINISTRATOR)) {
            return; // Admin can execute all permitted structural transitions
        }

        // Requester permissions (FR-41)
        if (roles.contains(Role.ROLE_REQUESTER) && !roles.contains(Role.ROLE_ADMINISTRATOR)
                && !roles.contains(Role.ROLE_SUPPORT_AGENT) && !roles.contains(Role.ROLE_RESOLVER)) {
            // Can only act on their own tickets
            if (!Objects.equals(ticket.getRequester().getId(), actor.getId())) {
                throw new BusinessException(ErrorCode.ACCESS_DENIED, "Requesters can only transition their own tickets");
            }
            // Permitted transitions for requester:
            // 1. Cancel own ticket before investigation or when pending input (FR-34)
            // 2. Resume IN_PROGRESS from PENDING_REQUESTER (providing input) (FR-33)
            // 3. Confirm resolution (CONFIRMED) or Close (CLOSED) (FR-20)
            // 4. Reopen (REOPENED) within 14-day window (FR-32)
            boolean allowed = (toStatus == TicketStatus.CANCELLED && (fromStatus == TicketStatus.NEW || fromStatus == TicketStatus.ASSIGNED || fromStatus == TicketStatus.PENDING_REQUESTER))
                    || (fromStatus == TicketStatus.PENDING_REQUESTER && toStatus == TicketStatus.IN_PROGRESS)
                    || (fromStatus == TicketStatus.RESOLVED && (toStatus == TicketStatus.CONFIRMED || toStatus == TicketStatus.CLOSED || toStatus == TicketStatus.REOPENED))
                    || (fromStatus == TicketStatus.CLOSED && toStatus == TicketStatus.REOPENED);

            if (!allowed) {
                throw new BusinessException(ErrorCode.ACCESS_DENIED,
                        String.format("Requester role is not permitted to transition ticket from '%s' to '%s'", fromStatus, toStatus));
            }
            return;
        }

        // Resolver permissions (FR-19, FR-33)
        if (roles.contains(Role.ROLE_RESOLVER)) {
            boolean allowed = (fromStatus == TicketStatus.ASSIGNED && toStatus == TicketStatus.IN_PROGRESS)
                    || (fromStatus == TicketStatus.IN_PROGRESS && (toStatus == TicketStatus.PENDING_REQUESTER || toStatus == TicketStatus.RESOLVED || toStatus == TicketStatus.ASSIGNED))
                    || (fromStatus == TicketStatus.PENDING_REQUESTER && toStatus == TicketStatus.IN_PROGRESS)
                    || (fromStatus == TicketStatus.REOPENED && toStatus == TicketStatus.IN_PROGRESS);

            if (!allowed && !roles.contains(Role.ROLE_SUPPORT_AGENT)) {
                throw new BusinessException(ErrorCode.ACCESS_DENIED,
                        String.format("Resolver role is not permitted to transition ticket from '%s' to '%s'", fromStatus, toStatus));
            }
            return;
        }

        // Support Agent permissions (FR-10, FR-31, FR-34)
        if (roles.contains(Role.ROLE_SUPPORT_AGENT)) {
            // Agents can execute all triage, assignment, cancellation, rejection, and resolution flows
            return;
        }

        throw new BusinessException(ErrorCode.ACCESS_DENIED, "Insufficient privileges for requested state transition");
    }
}
