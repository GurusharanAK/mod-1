package com.org.dos.support.ticket.statemachine;

import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.dto.TicketStatusHistoryResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketStatusHistory;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.ticket.service.TicketService;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Service enforcing the strict SRS v1.2 12-state ticket lifecycle state machine,
 * RBAC transition guards, optimistic locking, and audit logging.
 * Traceability: FR-13, FR-18, FR-19, FR-20, FR-32, FR-33, FR-34, NFR-14, §3.3
 */
@Service
public class TicketStateMachineService {

    private static final Logger log = LoggerFactory.getLogger(TicketStateMachineService.class);

    private final TicketRepository ticketRepository;
    private final TicketStatusHistoryRepository historyRepository;
    private final TicketService ticketService;
    private final AuditService auditService;
    private final DepartmentRepository departmentRepository;
    private final SlaCalculationService slaCalculationService;
    private final DynamicConfigService dynamicConfigService;
    private final NotificationService notificationService;

    private static final Map<TicketStatus, Set<TicketStatus>> PERMITTED_TRANSITIONS = new EnumMap<>(TicketStatus.class);

    static {
        PERMITTED_TRANSITIONS.put(TicketStatus.SUBMITTED, Set.of(
                TicketStatus.TRIAGE, TicketStatus.MANUAL_TRIAGE, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.TRIAGE, Set.of(
                TicketStatus.CLASSIFIED, TicketStatus.MANUAL_TRIAGE, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.MANUAL_TRIAGE, Set.of(
                TicketStatus.CLASSIFIED, TicketStatus.ASSIGNMENT_PENDING, TicketStatus.REJECTED,
                TicketStatus.DUPLICATE, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.CLASSIFIED, Set.of(
                TicketStatus.ASSIGNMENT_PENDING, TicketStatus.ASSIGNED, TicketStatus.MANUAL_TRIAGE,
                TicketStatus.REJECTED, TicketStatus.DUPLICATE, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.ASSIGNMENT_PENDING, Set.of(
                TicketStatus.ASSIGNED, TicketStatus.MANUAL_TRIAGE, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.ASSIGNED, Set.of(
                TicketStatus.IN_PROGRESS, TicketStatus.PENDING_REQUESTER, TicketStatus.ASSIGNMENT_PENDING,
                TicketStatus.ASSIGNED, TicketStatus.CANCELLED, TicketStatus.DUPLICATE, TicketStatus.REJECTED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.IN_PROGRESS, Set.of(
                TicketStatus.PENDING_REQUESTER, TicketStatus.RESOLVED, TicketStatus.CANCELLED,
                TicketStatus.ASSIGNMENT_PENDING, TicketStatus.ASSIGNED, TicketStatus.DUPLICATE, TicketStatus.REJECTED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.PENDING_REQUESTER, Set.of(
                TicketStatus.IN_PROGRESS, TicketStatus.RESOLVED, TicketStatus.CLOSED, TicketStatus.CANCELLED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.RESOLVED, Set.of(
                TicketStatus.CLOSED, TicketStatus.REOPENED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.CLOSED, Set.of(
                TicketStatus.REOPENED
        ));
        PERMITTED_TRANSITIONS.put(TicketStatus.REOPENED, Set.of(
                TicketStatus.ASSIGNED, TicketStatus.ASSIGNMENT_PENDING, TicketStatus.IN_PROGRESS, TicketStatus.TRIAGE
        ));
        // Terminal states
        PERMITTED_TRANSITIONS.put(TicketStatus.CANCELLED, Set.of());
        PERMITTED_TRANSITIONS.put(TicketStatus.DUPLICATE, Set.of());
        PERMITTED_TRANSITIONS.put(TicketStatus.REJECTED, Set.of());
    }

    public TicketStateMachineService(
            TicketRepository ticketRepository,
            TicketStatusHistoryRepository historyRepository,
            @Lazy TicketService ticketService) {
        this(ticketRepository, historyRepository, ticketService, null, null);
    }

    public TicketStateMachineService(
            TicketRepository ticketRepository,
            TicketStatusHistoryRepository historyRepository,
            @Lazy TicketService ticketService,
            AuditService auditService,
            DepartmentRepository departmentRepository) {
        this(ticketRepository, historyRepository, ticketService, auditService,
                departmentRepository, null, null, null);
    }

    @Autowired
    public TicketStateMachineService(
            TicketRepository ticketRepository,
            TicketStatusHistoryRepository historyRepository,
            @Lazy TicketService ticketService,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) DepartmentRepository departmentRepository,
            @Lazy @Autowired(required = false) SlaCalculationService slaCalculationService,
            @Autowired(required = false) DynamicConfigService dynamicConfigService,
            @Autowired(required = false) NotificationService notificationService) {
        this.ticketRepository = ticketRepository;
        this.historyRepository = historyRepository;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.departmentRepository = departmentRepository;
        this.slaCalculationService = slaCalculationService;
        this.dynamicConfigService = dynamicConfigService;
        this.notificationService = notificationService;
    }

    /**
     * Executes a state transition after enforcing RBAC permissions, optimistic locking,
     * SRS state-machine matrix, and lifecycle business rules.
     */
    @Transactional
    public TicketResponse transitionTicket(Long ticketId, StatusTransitionRequest request, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        TicketStatus fromStatus = ticket.getStatus();
        TicketStatus toStatus = request.targetStatus();

        // 1. Validate Role-Based Transition Permissions BEFORE matrix check (FR-41, §3.3)
        validateRolePermissions(ticket, fromStatus, toStatus, actor);

        // 2. Optimistic Locking version guard (NFR-14, §3.3)
        if (request.expectedVersion() != null && !Objects.equals(request.expectedVersion(), ticket.getVersion())) {
            throw new BusinessException(ErrorCode.CONCURRENT_MODIFICATION,
                    String.format("Version mismatch for ticket %s: expected %d, actual %d",
                            ticket.getTicketNumber(), request.expectedVersion(), ticket.getVersion()));
        }

        // 3. Validate State Transition Permitted in Matrix (FR-18, §4)
        Set<TicketStatus> allowedTargets = PERMITTED_TRANSITIONS.getOrDefault(fromStatus, Set.of());
        if (!allowedTargets.contains(toStatus)) {
            throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    String.format("Transition from status '%s' to '%s' is not permitted", fromStatus, toStatus));
        }

        Instant now = Instant.now();
        String reason = (request.reason() != null && !request.reason().isBlank())
                ? request.reason().trim()
                : "Transitioned from " + fromStatus + " to " + toStatus;

        int reopenWindowDays = dynamicConfigService != null
                ? dynamicConfigService.getInt("ticket.reopen-window-days", 14) : 14;

        // 4. Business Rule: Transition to RESOLVED (FR-19, FR-20, FR-32)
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
            ticket.setReopenEligibleUntil(now.plus(Duration.ofDays(reopenWindowDays)));
            Instant autoCloseAt = (slaCalculationService != null)
                    ? slaCalculationService.calculateAutoClosureDeadlineAndCheckBreach(ticket, now)
                    : now.plus(Duration.ofDays(5));
            ticket.setAutoClosureDeadline(autoCloseAt);
        }

        // 5. Business Rule: Transition to CLOSED sets closedAt & reopen window (§3.3)
        if (toStatus == TicketStatus.CLOSED) {
            ticket.setClosedAt(now);
            ticket.setReopenEligibleUntil(now.plus(Duration.ofDays(reopenWindowDays)));
            ticket.setAutoClosureDeadline(null);
        }

        // 6. First Response tracking (FR-14, FR-16)
        if ((toStatus == TicketStatus.IN_PROGRESS || toStatus == TicketStatus.PENDING_REQUESTER || toStatus == TicketStatus.RESOLVED)
                && ticket.getFirstRespondedAt() == null) {
            if (slaCalculationService != null) {
                slaCalculationService.recordFirstResponse(ticket, actor);
            } else {
                ticket.setFirstRespondedAt(now);
            }
            log.info("Ticket [{}] recorded first response at {}", ticket.getTicketNumber(), now);
        }

        // 7. SLA pause / resume (FR-14, FR-33)
        if (toStatus == TicketStatus.PENDING_REQUESTER) {
            ticket.setSlaLastPausedAt(now);
            ticket.setPendingRequesterSince(now);
            log.info("Ticket [{}] entered PENDING_REQUESTER. SLA clock paused at: {}", ticket.getTicketNumber(), now);
        } else if (fromStatus == TicketStatus.PENDING_REQUESTER && ticket.getSlaLastPausedAt() != null) {
            if (slaCalculationService != null) {
                slaCalculationService.resumeSlaAfterRequesterReply(ticket);
            } else {
                long pauseSeconds = Math.max(0, Duration.between(ticket.getSlaLastPausedAt(), now).toSeconds());
                ticket.setSlaPausedTotalSeconds(ticket.getSlaPausedTotalSeconds() + pauseSeconds);
                if (ticket.getResponseDeadline() != null) {
                    ticket.setResponseDeadline(ticket.getResponseDeadline().plusSeconds(pauseSeconds));
                }
                if (ticket.getResolutionDeadline() != null) {
                    ticket.setResolutionDeadline(ticket.getResolutionDeadline().plusSeconds(pauseSeconds));
                }
                ticket.setSlaLastPausedAt(null);
                ticket.setPendingRequesterSince(null);
            }
            log.info("Ticket [{}] left PENDING_REQUESTER to [{}]. SLA clock resumed",
                    ticket.getTicketNumber(), toStatus);
        }

        // 8. Reopening within 14-day window & clearing prior resolution/closure timestamps (FR-32, §3.3)
        if (toStatus == TicketStatus.REOPENED) {
            if (ticket.getReopenEligibleUntil() != null && now.isAfter(ticket.getReopenEligibleUntil())) {
                throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                        "14-day reopen eligibility window has expired. Please submit a new ticket (FR-32)");
            }
            ticket.setResolvedAt(null);
            ticket.setClosedAt(null);
            ticket.setAutoClosureDeadline(null);
            ticket.setReopenEligibleUntil(null);
        }

        // 9. Cancellation / Rejection / Duplicate (FR-34, §3.3)
        if (toStatus == TicketStatus.CANCELLED || toStatus == TicketStatus.REJECTED || toStatus == TicketStatus.DUPLICATE) {
            if (request.reason() == null || request.reason().isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "Mandatory justification reason required when cancelling, rejecting, or marking duplicate (FR-34)");
            }
            ticket.setCancellationReason(reason);
        }

        if (toStatus == TicketStatus.DUPLICATE) {
            if (request.duplicateOfTicketNumber() == null || request.duplicateOfTicketNumber().isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "duplicateOfTicketNumber is mandatory when marking a ticket as DUPLICATE");
            }
            ticket.setDuplicateOfTicketNumber(request.duplicateOfTicketNumber().trim());
        }

        // 10. Persist Status & Immutable History
        ticket.setStatus(toStatus);
        ticket = ticketRepository.save(ticket);

        TicketStatusHistory history = new TicketStatusHistory(
                ticket,
                fromStatus,
                toStatus,
                actor,
                "USER",
                reason
        );
        historyRepository.save(history);

        if (auditService != null) {
            auditService.logEvent(
                    "TICKET",
                    ticket.getTicketNumber(),
                    "STATUS_TRANSITION",
                    actor.getUsername(),
                    "USER",
                    actor.getRoles().toString(),
                    Map.of(
                            "fromStatus", fromStatus.name(),
                            "toStatus", toStatus.name(),
                            "reason", reason
                    )
            );
        }

        if (notificationService != null) {
            notificationService.notifyTicketEvent(
                    "TICKET_" + toStatus.name(),
                    ticket,
                    "Ticket " + ticket.getTicketNumber() + " moved to " + toStatus.name(),
                    reason
            );
        }

        log.info("Ticket [{}] transitioned from [{}] to [{}] by [{}] ({})",
                ticket.getTicketNumber(), fromStatus, toStatus, actor.getUsername(), reason);

        return ticketService.toResponse(ticket);
    }

    /**
     * Internal workflow transition bypassing HTTP user role checks for system/AI/integration actors
     * while enforcing the SRS transition matrix, persisting immutable history, and writing audit logs.
     */
    @Transactional
    public Ticket systemTransition(Ticket ticket, TicketStatus targetStatus, User actor, String actorType, String reason) {
        TicketStatus fromStatus = ticket.getStatus();
        if (fromStatus == targetStatus) {
            return ticket;
        }
        Set<TicketStatus> allowedTargets = PERMITTED_TRANSITIONS.getOrDefault(fromStatus, Set.of());
        if (!allowedTargets.contains(targetStatus)) {
            throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    String.format("System transition from status '%s' to '%s' is not permitted", fromStatus, targetStatus));
        }

        User historyActor = actor != null ? actor : ticket.getRequester();
        String normalizedActorType = actorType != null ? actorType : "SYSTEM";
        String transitionReason = (reason != null && !reason.isBlank())
                ? reason
                : "System transition from " + fromStatus + " to " + targetStatus;

        Instant now = Instant.now();
        int reopenDays = dynamicConfigService != null
                ? dynamicConfigService.getInt("ticket.reopen-window-days", 14) : 14;

        if (targetStatus == TicketStatus.RESOLVED) {
            if (ticket.getResolver() == null && historyActor != null) {
                ticket.setResolver(historyActor);
            }
            ticket.setResolvedAt(now);
            ticket.setReopenEligibleUntil(now.plus(Duration.ofDays(reopenDays)));
            Instant autoCloseAt = (slaCalculationService != null)
                    ? slaCalculationService.calculateAutoClosureDeadlineAndCheckBreach(ticket, now)
                    : now.plus(Duration.ofDays(5));
            ticket.setAutoClosureDeadline(autoCloseAt);
        } else if (targetStatus == TicketStatus.CLOSED) {
            ticket.setClosedAt(now);
            ticket.setReopenEligibleUntil(now.plus(Duration.ofDays(reopenDays)));
            ticket.setAutoClosureDeadline(null);
        } else if (targetStatus == TicketStatus.REOPENED) {
            ticket.setResolvedAt(null);
            ticket.setClosedAt(null);
            ticket.setAutoClosureDeadline(null);
            ticket.setReopenEligibleUntil(null);
        }

        if ((targetStatus == TicketStatus.IN_PROGRESS || targetStatus == TicketStatus.PENDING_REQUESTER || targetStatus == TicketStatus.RESOLVED)
                && ticket.getFirstRespondedAt() == null) {
            if (slaCalculationService != null) {
                slaCalculationService.recordFirstResponse(ticket, historyActor);
            } else {
                ticket.setFirstRespondedAt(now);
            }
        }

        if (targetStatus == TicketStatus.PENDING_REQUESTER) {
            ticket.setSlaLastPausedAt(now);
            ticket.setPendingRequesterSince(now);
        } else if (fromStatus == TicketStatus.PENDING_REQUESTER && ticket.getSlaLastPausedAt() != null) {
            if (slaCalculationService != null) {
                slaCalculationService.resumeSlaAfterRequesterReply(ticket);
            } else {
                ticket.setSlaLastPausedAt(null);
                ticket.setPendingRequesterSince(null);
            }
        }

        ticket.setStatus(targetStatus);
        ticket = ticketRepository.save(ticket);

        if (historyActor != null) {
            historyRepository.save(new TicketStatusHistory(
                    ticket,
                    fromStatus,
                    targetStatus,
                    historyActor,
                    normalizedActorType,
                    transitionReason
            ));
        }

        if (auditService != null) {
            auditService.logEvent(
                    "TICKET",
                    ticket.getTicketNumber(),
                    "STATUS_TRANSITION",
                    historyActor != null ? historyActor.getUsername() : "SYSTEM",
                    normalizedActorType,
                    null,
                    Map.of(
                            "fromStatus", fromStatus.name(),
                            "toStatus", targetStatus.name(),
                            "reason", transitionReason
                    )
            );
        }
        return ticket;
    }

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
        if (roles == null || roles.isEmpty()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Insufficient privileges for requested state transition");
        }

        if (roles.contains(Role.ROLE_ADMINISTRATOR)) {
            return;
        }

        // Check multi-role requester privileges on own ticket first (§3.3)
        boolean isOwnTicket = ticket.getRequester() != null && Objects.equals(ticket.getRequester().getId(), actor.getId());
        if (roles.contains(Role.ROLE_REQUESTER) && isOwnTicket && isRequesterTransitionPermitted(fromStatus, toStatus)) {
            return;
        }

        if (roles.contains(Role.ROLE_SUPPORT_AGENT)) {
            return;
        }

        if (roles.contains(Role.ROLE_RESOLVER)) {
            if (!isResolverAssignedOrSameDepartment(ticket, actor)) {
                throw new BusinessException(ErrorCode.ACCESS_DENIED,
                        "Resolver can only transition tickets assigned to them or their department");
            }
            if (isResolverTransitionPermitted(fromStatus, toStatus)) {
                return;
            }
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    String.format("Resolver role is not permitted to transition ticket from '%s' to '%s'", fromStatus, toStatus));
        }

        if (roles.contains(Role.ROLE_REQUESTER)) {
            if (!isOwnTicket) {
                throw new BusinessException(ErrorCode.ACCESS_DENIED, "Requesters can only transition their own tickets");
            }
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    String.format("Requester role is not permitted to transition ticket from '%s' to '%s'", fromStatus, toStatus));
        }

        throw new BusinessException(ErrorCode.ACCESS_DENIED, "Insufficient privileges for requested state transition");
    }

    private boolean isRequesterTransitionPermitted(TicketStatus fromStatus, TicketStatus toStatus) {
        return (toStatus == TicketStatus.CANCELLED && (fromStatus == TicketStatus.SUBMITTED
                        || fromStatus == TicketStatus.TRIAGE
                        || fromStatus == TicketStatus.MANUAL_TRIAGE
                        || fromStatus == TicketStatus.CLASSIFIED
                        || fromStatus == TicketStatus.ASSIGNMENT_PENDING
                        || fromStatus == TicketStatus.ASSIGNED
                        || fromStatus == TicketStatus.PENDING_REQUESTER))
                || (fromStatus == TicketStatus.PENDING_REQUESTER && toStatus == TicketStatus.IN_PROGRESS)
                || (fromStatus == TicketStatus.RESOLVED && (toStatus == TicketStatus.CLOSED || toStatus == TicketStatus.REOPENED))
                || (fromStatus == TicketStatus.CLOSED && toStatus == TicketStatus.REOPENED);
    }

    private boolean isResolverTransitionPermitted(TicketStatus fromStatus, TicketStatus toStatus) {
        return (fromStatus == TicketStatus.ASSIGNED && (toStatus == TicketStatus.IN_PROGRESS
                        || toStatus == TicketStatus.PENDING_REQUESTER
                        || toStatus == TicketStatus.DUPLICATE
                        || toStatus == TicketStatus.REJECTED))
                || (fromStatus == TicketStatus.IN_PROGRESS && (toStatus == TicketStatus.PENDING_REQUESTER
                        || toStatus == TicketStatus.RESOLVED
                        || toStatus == TicketStatus.ASSIGNED
                        || toStatus == TicketStatus.DUPLICATE
                        || toStatus == TicketStatus.REJECTED))
                || (fromStatus == TicketStatus.PENDING_REQUESTER && (toStatus == TicketStatus.IN_PROGRESS || toStatus == TicketStatus.RESOLVED))
                || (fromStatus == TicketStatus.REOPENED && toStatus == TicketStatus.IN_PROGRESS);
    }

    private boolean isResolverAssignedOrSameDepartment(Ticket ticket, User actor) {
        if (ticket.getAssignedUser() != null && Objects.equals(ticket.getAssignedUser().getId(), actor.getId())) {
            return true;
        }
        String actorDept = actor.getDepartment();
        if (actorDept == null || actorDept.isBlank()) {
            return false;
        }
        if (ticket.getAssignedTeam() != null && actorDept.equalsIgnoreCase(ticket.getAssignedTeam())) {
            return true;
        }
        if (ticket.getDepartmentId() != null && departmentRepository != null) {
            Optional<Department> deptOpt = departmentRepository.findById(ticket.getDepartmentId());
            if (deptOpt.isPresent()) {
                Department dept = deptOpt.get();
                return actorDept.equalsIgnoreCase(dept.getName()) || actorDept.equalsIgnoreCase(dept.getCode());
            }
        }
        return false;
    }
}
