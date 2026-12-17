package com.org.dos.support.integration.assignment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.assignment.client.AssignmentClient;
import com.org.dos.support.integration.assignment.client.AssignmentDispatchResult;
import com.org.dos.support.integration.assignment.dto.AcceptTicketRequest;
import com.org.dos.support.integration.assignment.dto.AssigneeOptionResponse;
import com.org.dos.support.integration.assignment.dto.AssignmentCallbackRequest;
import com.org.dos.support.integration.assignment.dto.AssignmentHistoryResponse;
import com.org.dos.support.integration.assignment.dto.EscalateTicketRequest;
import com.org.dos.support.integration.assignment.dto.ReassignTicketRequest;
import com.org.dos.support.integration.jira.repository.UserJiraConnectionRepository;
import com.org.dos.support.integration.jira.service.JiraService;
import com.org.dos.support.integration.model.ProcessedWebhookEvent;
import com.org.dos.support.integration.model.TicketAssignmentHistory;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.service.TicketService;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Service orchestrating ticket assignment, external system dispatch, webhook processing,
 * reassignment, and SLA escalation handling.
 * Traceability: FR-11, FR-12, FR-17, §8
 */
@Service
public class AssignmentService {

    private static final Logger log = LoggerFactory.getLogger(AssignmentService.class);
    private static final Set<TicketStatus> ACTIVE_LOAD_STATUSES = Set.of(
            TicketStatus.ASSIGNED,
            TicketStatus.IN_PROGRESS,
            TicketStatus.PENDING_REQUESTER,
            TicketStatus.REOPENED
    );

    private final TicketRepository ticketRepository;
    private final UserRepository userRepository;
    private final TicketAssignmentHistoryRepository assignmentHistoryRepository;
    private final ProcessedWebhookEventRepository webhookEventRepository;
    private final AssignmentClient assignmentClient;
    private final IntegrationRetryService retryService;
    private final TicketStateMachineService stateMachineService;
    private final SlaCalculationService slaCalculationService;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private DepartmentRepository departmentRepository;

    @Autowired(required = false)
    private JiraService jiraService;

    @Lazy
    @Autowired(required = false)
    private TicketService ticketService;

    @Autowired(required = false)
    private EntityManager entityManager;

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private DynamicConfigService dynamicConfigService;

    @Autowired(required = false)
    private UserJiraConnectionRepository userJiraConnectionRepository;

    @Value("${dos.integrations.assignment.mock-enabled:true}")
    private boolean mockEnabled = true;

    public AssignmentService(
            TicketRepository ticketRepository,
            UserRepository userRepository,
            TicketAssignmentHistoryRepository assignmentHistoryRepository,
            ProcessedWebhookEventRepository webhookEventRepository,
            AssignmentClient assignmentClient,
            IntegrationRetryService retryService,
            TicketStateMachineService stateMachineService,
            SlaCalculationService slaCalculationService) {
        this(ticketRepository, userRepository, assignmentHistoryRepository, webhookEventRepository,
                assignmentClient, retryService, stateMachineService, slaCalculationService, null, null, null);
    }

    public AssignmentService(
            TicketRepository ticketRepository,
            UserRepository userRepository,
            TicketAssignmentHistoryRepository assignmentHistoryRepository,
            ProcessedWebhookEventRepository webhookEventRepository,
            AssignmentClient assignmentClient,
            IntegrationRetryService retryService,
            TicketStateMachineService stateMachineService,
            SlaCalculationService slaCalculationService,
            AuditService auditService) {
        this(ticketRepository, userRepository, assignmentHistoryRepository, webhookEventRepository,
                assignmentClient, retryService, stateMachineService, slaCalculationService, auditService, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AssignmentService(
            TicketRepository ticketRepository,
            UserRepository userRepository,
            TicketAssignmentHistoryRepository assignmentHistoryRepository,
            ProcessedWebhookEventRepository webhookEventRepository,
            AssignmentClient assignmentClient,
            IntegrationRetryService retryService,
            TicketStateMachineService stateMachineService,
            SlaCalculationService slaCalculationService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) AuditService auditService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) NotificationService notificationService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) ObjectMapper objectMapper) {
        this.ticketRepository = ticketRepository;
        this.userRepository = userRepository;
        this.assignmentHistoryRepository = assignmentHistoryRepository;
        this.webhookEventRepository = webhookEventRepository;
        this.assignmentClient = assignmentClient;
        this.retryService = retryService;
        this.stateMachineService = stateMachineService;
        this.slaCalculationService = slaCalculationService;
        this.auditService = auditService;
        this.notificationService = notificationService;
        this.objectMapper = objectMapper;
    }

    /**
     * Dispatches a classified ticket to the external Assignment System (FR-11).
     */
    public AssignmentDispatchResult dispatchTicket(Long ticketId, User actor) {
        DispatchPrep prep = runInRequiredTx(() -> {
            Ticket ticket = ticketRepository.findById(ticketId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));
            materializeTicketForClient(ticket);
            String actorUsername = actor != null ? actor.getUsername() : "SYSTEM";
            String actorType = actor != null ? "USER" : "SYSTEM";
            String actorRoles = actor != null ? actor.getRoles().toString() : null;
            return new DispatchPrep(ticket, "ASSIGN-" + ticket.getTicketNumber(), actorUsername, actorType, actorRoles);
        });

        AssignmentDispatchResult result = null;
        Exception dispatchError = null;
        try {
            result = assignmentClient.dispatchTicket(prep.ticket(), prep.idempotencyKey());
        } catch (Exception ex) {
            dispatchError = ex;
        }

        final AssignmentDispatchResult finalResult = result;
        final Exception finalError = dispatchError;
        return runInRequiredTx(() -> {
            Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
            if (finalError == null) {
                if (managedTicket.getStatus() == TicketStatus.CLASSIFIED) {
                    managedTicket = stateMachineService.systemTransition(managedTicket, TicketStatus.ASSIGNMENT_PENDING, actor, "SYSTEM",
                            "Dispatched to external assignment system");
                }
                if (auditService != null) {
                    auditService.logEvent("TICKET", managedTicket.getTicketNumber(), "ASSIGNMENT_DISPATCHED",
                            prep.actorUsername(), prep.actorType(), prep.actorRoles(),
                            Map.of("trackingId", finalResult.externalTrackingId() != null ? finalResult.externalTrackingId() : ""));
                }
                log.info("Dispatched ticket [{}] to Assignment System: {}",
                        managedTicket.getTicketNumber(), finalResult.externalTrackingId());
                if (mockEnabled && finalResult != null && finalResult.success()) {
                    completeMockAssignment(managedTicket, actor);
                }
                return finalResult;
            } else {
                log.error("Failed to dispatch ticket [{}] to Assignment System: {}",
                        managedTicket.getTicketNumber(), finalError.getMessage());
                retryService.recordFailure(managedTicket, "ASSIGNMENT_SYSTEM", "DISPATCH",
                        serializeDispatchPayload(managedTicket, prep.idempotencyKey()), finalError.getMessage());
                if (auditService != null) {
                    auditService.logFailureEvent("TICKET", managedTicket.getTicketNumber(), "ASSIGNMENT_DISPATCH_FAILED",
                            prep.actorUsername(), "INTEGRATION", null,
                            Map.of("error", finalError.getMessage() != null ? finalError.getMessage() : "unknown"));
                }
                return new AssignmentDispatchResult(false, null, "Failed, queued for retry: " + finalError.getMessage());
            }
        });
    }

    /**
     * Inbound webhook callback from the Assignment System (FR-12).
     * Enforces strict idempotency and updates ticket status to ASSIGNED.
     */
    @Transactional
    public boolean handleAssignmentCallback(AssignmentCallbackRequest request, String idempotencyKey) {
        // 1. Idempotency Check
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            if (webhookEventRepository.existsByIdempotencyKey(idempotencyKey)) {
                log.info("Webhook callback with idempotency key [{}] already processed; acknowledging duplicate safely.", idempotencyKey);
                return true;
            }
        }

        // 2. Locate Ticket
        Ticket ticket = ticketRepository.findByTicketNumber(request.ticketNumber())
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found for number: " + request.ticketNumber()));

        // 3. Resolve Assignee User (if provided)
        User assignedUser = null;
        if (request.assignedUsername() != null && !request.assignedUsername().isBlank()) {
            assignedUser = userRepository.findByUsername(request.assignedUsername()).orElse(null);
        }

        // System user fallback for assignedBy
        User systemActor = userRepository.findByUsername("admin")
                .orElseGet(() -> userRepository.findAll().stream().findFirst()
                        .orElseThrow(() -> new IllegalStateException("No user available for system assignment")));

        // 4. Update Ticket Assignment
        ticket.setAssignedTeam(request.assignedTeam());
        Optional<Department> callbackDept = resolveDepartment(request.assignedTeam());
        if (callbackDept.isPresent()) {
            ticket.setDepartmentId(callbackDept.get().getId());
        }
        ticket.setAssignedUser(assignedUser);
        ticket.setAssignedUserName(assignedUser != null ? assignedUser.getFullName() : request.assignedUsername());
        ticket.setAssignedAt(Instant.now());

        // 5. State Transition to ASSIGNED via state machine for workflow integrity (§3.3)
        if (ticket.getStatus() == TicketStatus.SUBMITTED) {
            ticket = stateMachineService.systemTransition(ticket, TicketStatus.TRIAGE, systemActor, "INTEGRATION",
                    "Auto-advancing submitted ticket on assignment webhook");
        }
        if (ticket.getStatus() == TicketStatus.TRIAGE) {
            ticket = stateMachineService.systemTransition(ticket, TicketStatus.CLASSIFIED, systemActor, "INTEGRATION",
                    "Auto-classifying ticket on assignment webhook");
        }
        if (ticket.getStatus() == TicketStatus.CLASSIFIED
                || ticket.getStatus() == TicketStatus.ASSIGNMENT_PENDING
                || ticket.getStatus() == TicketStatus.REOPENED) {
            ticket = stateMachineService.systemTransition(ticket, TicketStatus.ASSIGNED, systemActor, "INTEGRATION",
                    request.note() != null ? request.note() : "Assigned via external Assignment System callback");
        } else {
            ticketRepository.save(ticket);
        }

        if (auditService != null) {
            auditService.logEvent("TICKET", ticket.getTicketNumber(), "ASSIGNMENT_CALLBACK_APPLIED",
                    systemActor.getUsername(), "INTEGRATION", null,
                    Map.of("assignedTeam", request.assignedTeam() != null ? request.assignedTeam() : "",
                            "assignedUsername", request.assignedUsername() != null ? request.assignedUsername() : ""));
        }

        // 6. Record Assignment History Audit
        TicketAssignmentHistory history = new TicketAssignmentHistory(
                ticket,
                request.assignedTeam(),
                assignedUser,
                systemActor,
                request.note() != null ? request.note() : "Assigned via external Assignment System callback"
        );
        assignmentHistoryRepository.save(history);

        // 7. Record Idempotent Webhook Event
        String finalKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? idempotencyKey
                : "WH-ASSIGN-" + request.ticketNumber() + "-" + Instant.now().toEpochMilli();
        webhookEventRepository.save(new ProcessedWebhookEvent(finalKey, "ASSIGNMENT_SYSTEM"));

        log.info("Successfully processed assignment callback for ticket [{}]: Team [{}], Assignee [{}]",
                ticket.getTicketNumber(), request.assignedTeam(), ticket.getAssignedUserName());
        return true;
    }

    /**
     * Reassigns a ticket to another team, department, or resolver (FR-17).
     */
    public void reassignTicket(Long ticketId, ReassignTicketRequest request, User actor) {
        reassignTicket(ticketId, request, null, actor);
    }

    public void reassignTicket(Long ticketId, ReassignTicketRequest request, String ifMatchHeader, User actor) {
        ReassignPrep prep = runInRequiredTx(() -> {
            Ticket ticket = ticketRepository.findById(ticketId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

            validateReassignOrEscalateAccessAndVersion(
                    ticket, actor, ifMatchHeader, request != null ? request.expectedVersion() : null);

            Long previousDepartmentId = ticket.getDepartmentId();
            boolean departmentChanged = request.targetDepartmentId() != null
                    && !Objects.equals(previousDepartmentId, request.targetDepartmentId());

            Department targetDept = null;
            if (request.targetDepartmentId() != null) {
                ticket.setDepartmentId(request.targetDepartmentId());
                if (departmentRepository != null) {
                    targetDept = departmentRepository.findById(request.targetDepartmentId()).orElse(null);
                }
            }

            if (request.assignedTeam() != null && !request.assignedTeam().isBlank()) {
                ticket.setAssignedTeam(request.assignedTeam().trim());
            } else if (targetDept != null) {
                ticket.setAssignedTeam(targetDept.getName());
            }

            User targetUser = null;
            boolean explicitTargetUser = request.targetUsername() != null && !request.targetUsername().isBlank();
            if (explicitTargetUser) {
                targetUser = resolveTargetUser(request.targetUsername());
                ticket.setAssignedUser(targetUser);
                ticket.setAssignedUserName(targetUser.getFullName());
            } else if (departmentChanged) {
                ticket.setAssignedUser(null);
                ticket.setAssignedUserName(null);
            }

            ticket.setAssignedAt(Instant.now());
            String transitionReason = request.reason() != null && !request.reason().isBlank()
                    ? request.reason()
                    : "Ticket reassigned";
            if (explicitTargetUser || mockEnabled) {
                if (ticket.getStatus() == TicketStatus.CLASSIFIED
                        || ticket.getStatus() == TicketStatus.ASSIGNMENT_PENDING
                        || ticket.getStatus() == TicketStatus.IN_PROGRESS
                        || ticket.getStatus() == TicketStatus.REOPENED) {
                    if (stateMachineService != null) {
                        ticket = stateMachineService.systemTransition(ticket, TicketStatus.ASSIGNED, actor, "USER", transitionReason);
                    } else {
                        ticket.setStatus(TicketStatus.ASSIGNED);
                    }
                }
            } else if ((ticket.getStatus() == TicketStatus.ASSIGNED || ticket.getStatus() == TicketStatus.IN_PROGRESS)
                    && stateMachineService != null) {
                ticket = stateMachineService.systemTransition(ticket, TicketStatus.ASSIGNMENT_PENDING, actor, "USER", transitionReason);
            }
            ticket = ticketRepository.save(ticket);

            TicketAssignmentHistory history = new TicketAssignmentHistory(
                    ticket,
                    ticket.getAssignedTeam(),
                    targetUser,
                    actor,
                    request.reason()
            );
            assignmentHistoryRepository.save(history);

            if (auditService != null) {
                auditService.logEvent("TICKET", ticket.getTicketNumber(), "TICKET_REASSIGNED",
                        actor.getUsername(), "USER", actor.getRoles().toString(),
                        Map.of("assignedTeam", ticket.getAssignedTeam() != null ? ticket.getAssignedTeam() : "",
                                "assignedUser", ticket.getAssignedUserName() != null ? ticket.getAssignedUserName() : "",
                                "reason", request.reason() != null ? request.reason() : ""));
            }

            materializeTicketForClient(ticket);
            String reassignKey = "REASSIGN-" + ticket.getTicketNumber() + "-" + UUID.randomUUID().toString().substring(0, 8);
            log.info("Ticket [{}] reassigned by [{}] to team [{}] user [{}]. Reason: {}",
                    ticket.getTicketNumber(), actor.getUsername(), ticket.getAssignedTeam(), ticket.getAssignedUserName(), request.reason());
            return new ReassignPrep(ticket, reassignKey, ticket.getAssignedTeam());
        });

        Exception dispatchError = null;
        try {
            assignmentClient.dispatchTicket(prep.ticket(), prep.reassignKey());
        } catch (Exception ex) {
            dispatchError = ex;
        }

        final Exception finalError = dispatchError;
        runInRequiredTx(() -> {
            Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
            if (finalError != null) {
                log.warn("Reassignment dispatch failed for ticket [{}], queued for retry: {}",
                        managedTicket.getTicketNumber(), finalError.getMessage());
                retryService.recordFailure(managedTicket, "ASSIGNMENT_SYSTEM", "DISPATCH",
                        serializeDispatchPayload(managedTicket, prep.reassignKey()), finalError.getMessage());
            }
            if (notificationService != null) {
                notificationService.notifyTicketEvent(
                        "TICKET_REASSIGNED",
                        managedTicket,
                        "Ticket " + managedTicket.getTicketNumber() + " reassigned",
                        "Reassigned to team " + (prep.assignedTeam() != null ? prep.assignedTeam() : "-")
                );
            }
            return null;
        });
    }

    /**
     * Escalates a ticket due to SLA risk or operational bottleneck (FR-17).
     */
    @Transactional
    public void escalateTicket(Long ticketId, EscalateTicketRequest request, User actor) {
        escalateTicket(ticketId, request, null, actor);
    }

    @Transactional
    public void escalateTicket(Long ticketId, EscalateTicketRequest request, String ifMatchHeader, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        validateReassignOrEscalateAccessAndVersion(
                ticket, actor, ifMatchHeader, request != null ? request.expectedVersion() : null);

        ticket.setSlaAtRisk(true);
        if (request.newPriority() != null) {
            log.info("Escalating priority of ticket [{}] from [{}] to [{}]", ticket.getTicketNumber(), ticket.getPriority(), request.newPriority());
            ticket.setPriority(request.newPriority());
            slaCalculationService.applySlaToTicket(ticket);
        }
        ticketRepository.save(ticket);

        TicketAssignmentHistory history = new TicketAssignmentHistory(
                ticket,
                ticket.getAssignedTeam(),
                ticket.getAssignedUser(),
                actor,
                "ESCALATED: " + request.escalationReason()
        );
        assignmentHistoryRepository.save(history);

        if (auditService != null) {
            auditService.logEvent("TICKET", ticket.getTicketNumber(), "TICKET_ESCALATED",
                    actor.getUsername(), "USER", actor.getRoles().toString(),
                    Map.of("newPriority", request.newPriority() != null ? request.newPriority().name() : "",
                            "reason", request.escalationReason() != null ? request.escalationReason() : ""));
        }

        log.info("Ticket [{}] escalated by [{}]. Reason: {}", ticket.getTicketNumber(), actor.getUsername(), request.escalationReason());
    }

    /**
     * Explicitly accepts ticket ownership and initiates investigation (FR-12, FR-13, FR-41, NFR-14).
     */
    @Transactional
    public TicketResponse acceptTicket(
            Long ticketId,
            AcceptTicketRequest request,
            String ifMatchHeader,
            UserPrincipal currentUser) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        if (currentUser != null
                && dynamicConfigService != null
                && dynamicConfigService.getBoolean("jira.require-link-for-accept", false)
                && userJiraConnectionRepository != null
                && !userJiraConnectionRepository.existsByUserId(currentUser.getId())) {
            throw new BusinessException(ErrorCode.JIRA_ACCOUNT_NOT_LINKED,
                    "Link your Jira account in your profile before accepting tickets.");
        }

        // 1. Optimistic Concurrency Check (NFR-14)
        Integer headerVersion = parseIfMatchVersion(ifMatchHeader);
        Integer bodyVersion = request != null ? request.expectedVersion() : null;
        if (headerVersion != null && bodyVersion != null && !headerVersion.equals(bodyVersion)) {
            throw new OptimisticLockingFailureException("If-Match header version does not match request expectedVersion");
        }
        Integer expectedVersion = headerVersion != null ? headerVersion : bodyVersion;
        if (expectedVersion != null && !expectedVersion.equals(ticket.getVersion())) {
            throw new OptimisticLockingFailureException(
                    "Ticket was modified or accepted by another user; expected version "
                            + expectedVersion + " but found " + ticket.getVersion());
        }

        // 2. Department & Role Authorization (FR-41)
        if (currentUser == null || currentUser.getId() == null) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN, "Authentication required");
        }
        User actor = userRepository.findById(currentUser.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found: " + currentUser.getId()));
        if (!actor.isActive() || actor.isLocked()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "User account is inactive or locked");
        }

        Set<Role> roles = actor.getRoles() != null ? actor.getRoles() : Set.of();
        boolean isAdmin = roles.contains(Role.ROLE_ADMINISTRATOR);
        boolean isResolver = roles.contains(Role.ROLE_RESOLVER);
        if (!isAdmin && !isResolver) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Only resolvers and administrators can accept ticket ownership");
        }
        if (!isAdmin && !isResolverAuthorizedForDepartment(ticket, actor)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Resolver cannot accept tickets assigned to another department");
        }

        // 3. State & Ownership Eligibility Guard (§4.1-§4.2)
        TicketStatus initialStatus = ticket.getStatus();
        if (initialStatus != TicketStatus.ASSIGNMENT_PENDING
                && initialStatus != TicketStatus.ASSIGNED
                && initialStatus != TicketStatus.REOPENED
                && initialStatus != TicketStatus.IN_PROGRESS) {
            throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "Ticket cannot be accepted in status: " + initialStatus);
        }

        if (ticket.getAssignedUser() != null) {
            if (Objects.equals(ticket.getAssignedUser().getId(), actor.getId())) {
                if (initialStatus == TicketStatus.IN_PROGRESS) {
                    return toTicketResponse(ticket);
                }
            } else if (!isAdmin) {
                throw new BusinessException(ErrorCode.CONCURRENT_MODIFICATION,
                        "Ticket was already accepted or assigned to another user: " + ticket.getAssignedUserName());
            }
        }

        // 4. Atomic Ownership Assignment & Audit History (FR-12, FR-18)
        String acceptanceReason = (request != null && request.reason() != null && !request.reason().isBlank())
                ? request.reason().trim()
                : "Accepted ticket ownership";

        ticket.setAssignedUser(actor);
        ticket.setAssignedUserName(actor.getFullName());
        ticket.setAssignedAt(Instant.now());
        if (ticket.getDepartmentId() == null && actor.getDepartment() != null && !actor.getDepartment().isBlank()) {
            if (departmentRepository != null) {
                var dept = departmentRepository.findByCodeIgnoreCase(actor.getDepartment())
                        .or(() -> departmentRepository.findByNameIgnoreCase(actor.getDepartment()))
                        .orElse(null);
                if (dept != null) {
                    ticket.setDepartmentId(dept.getId());
                    if (ticket.getAssignedTeam() == null || ticket.getAssignedTeam().isBlank()) {
                        ticket.setAssignedTeam(dept.getName());
                    }
                }
            }
            if (ticket.getAssignedTeam() == null || ticket.getAssignedTeam().isBlank()) {
                ticket.setAssignedTeam(actor.getDepartment());
            }
        }
        ticket = ticketRepository.save(ticket);

        TicketAssignmentHistory history = new TicketAssignmentHistory(
                ticket,
                ticket.getAssignedTeam(),
                actor,
                actor,
                "SELF_ACCEPT: " + acceptanceReason
        );
        assignmentHistoryRepository.save(history);

        // 5. Lifecycle Transition (§4.2, FR-13)
        if (initialStatus == TicketStatus.ASSIGNMENT_PENDING) {
            if (stateMachineService != null) {
                stateMachineService.systemTransition(ticket, TicketStatus.ASSIGNED, actor, "USER", acceptanceReason);
            } else {
                ticket.setStatus(TicketStatus.ASSIGNED);
                ticket = ticketRepository.save(ticket);
            }
        }
        if (ticket.getStatus() == TicketStatus.ASSIGNED || ticket.getStatus() == TicketStatus.REOPENED) {
            if (stateMachineService != null) {
                stateMachineService.transitionTicket(
                        ticket.getId(),
                        new StatusTransitionRequest(TicketStatus.IN_PROGRESS, acceptanceReason, null, null, null, null),
                        actor
                );
                ticket = ticketRepository.findById(ticket.getId()).orElse(ticket);
            } else {
                ticket.setStatus(TicketStatus.IN_PROGRESS);
                ticket = ticketRepository.save(ticket);
            }
        }

        // 6. First Response SLA Tracking (FR-26)
        if (ticket.getFirstRespondedAt() == null) {
            if (slaCalculationService != null) {
                slaCalculationService.recordFirstResponse(ticket, actor);
            } else {
                ticket.setFirstRespondedAt(Instant.now());
                ticket = ticketRepository.save(ticket);
            }
        }

        // 7. Tamper-Evident Audit & Notification (FR-18)
        if (auditService != null) {
            auditService.logEvent(
                    "TICKET",
                    String.valueOf(ticket.getId()),
                    "TICKET_ACCEPTED",
                    actor.getUsername(),
                    "USER",
                    roles.toString(),
                    Map.of(
                            "ticketNumber", ticket.getTicketNumber(),
                            "assignedTeam", ticket.getAssignedTeam() != null ? ticket.getAssignedTeam() : "",
                            "assignedUser", actor.getFullName(),
                            "reason", acceptanceReason
                    )
            );
        }
        if (notificationService != null) {
            notificationService.notifyTicketEvent(
                    "TICKET_ASSIGNED",
                    ticket,
                    "Ticket " + ticket.getTicketNumber() + " accepted",
                    "Ownership accepted by " + actor.getFullName()
            );
        }

        if (entityManager != null) {
            entityManager.flush();
        }
        if (jiraService != null && ticket.getId() != null && actor.getId() != null) {
            final Long finalTicketId = ticket.getId();
            final Long finalActorId = actor.getId();
            Runnable notifyAction = () -> {
                try {
                    jiraService.notifyOwnershipAccepted(finalTicketId, finalActorId);
                } catch (Exception ex) {
                    log.warn("Non-blocking Jira ownership notification failed for ticketId [{}]: {}",
                            finalTicketId, ex.getMessage());
                }
            };
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        notifyAction.run();
                    }
                });
            } else {
                notifyAction.run();
            }
        }
        return toTicketResponse(ticket);
    }

    private void validateReassignOrEscalateAccessAndVersion(
            Ticket ticket,
            User actor,
            String ifMatchHeader,
            Integer bodyVersion) {
        if (actor == null) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required");
        }

        Integer headerVersion = parseIfMatchVersion(ifMatchHeader);
        if (headerVersion != null && bodyVersion != null && !headerVersion.equals(bodyVersion)) {
            throw new OptimisticLockingFailureException("If-Match header version does not match request expectedVersion");
        }
        Integer expectedVersion = headerVersion != null ? headerVersion : bodyVersion;
        if (expectedVersion != null && !expectedVersion.equals(ticket.getVersion())) {
            throw new OptimisticLockingFailureException(
                    "Ticket was modified by another user; expected version "
                            + expectedVersion + " but found " + ticket.getVersion());
        }

        TicketStatus status = ticket.getStatus();
        if (status == TicketStatus.CLOSED
                || status == TicketStatus.CANCELLED
                || status == TicketStatus.REJECTED
                || status == TicketStatus.DUPLICATE) {
            throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "Cannot reassign or escalate ticket in terminal status: " + status);
        }

        Set<Role> roles = actor.getRoles() != null ? actor.getRoles() : Set.of();
        boolean isAdminOrAgent = roles.contains(Role.ROLE_ADMINISTRATOR) || roles.contains(Role.ROLE_SUPPORT_AGENT);
        if (!isAdminOrAgent) {
            if (!roles.contains(Role.ROLE_RESOLVER) || !isResolverAuthorizedForDepartment(ticket, actor)) {
                throw new BusinessException(ErrorCode.ACCESS_DENIED,
                        "Resolver cannot reassign or escalate tickets belonging to another department");
            }
        }
    }

    private Integer parseIfMatchVersion(String ifMatchHeader) {
        if (ifMatchHeader == null || ifMatchHeader.isBlank()) {
            return null;
        }
        String normalized = ifMatchHeader.trim();
        if (normalized.startsWith("W/")) {
            normalized = normalized.substring(2).trim();
        }
        if (normalized.startsWith("\"") && normalized.endsWith("\"") && normalized.length() >= 2) {
            normalized = normalized.substring(1, normalized.length() - 1).trim();
        }
        try {
            return Integer.valueOf(normalized);
        } catch (NumberFormatException ex) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Invalid If-Match ETag version: " + ifMatchHeader);
        }
    }

    private boolean isResolverAuthorizedForDepartment(Ticket ticket, User actor) {
        boolean hasDeptConstraint = ticket.getDepartmentId() != null
                || (ticket.getAssignedTeam() != null && !ticket.getAssignedTeam().isBlank());
        if (!hasDeptConstraint) {
            return true;
        }
        String actorDept = actor.getDepartment();
        if (actorDept == null || actorDept.isBlank()) {
            return false;
        }
        if (ticket.getAssignedTeam() != null && matchesDepartmentReference(actorDept, ticket.getAssignedTeam())) {
            return true;
        }
        if (ticket.getDepartmentId() != null && departmentRepository != null) {
            return departmentRepository.findById(ticket.getDepartmentId())
                    .map(dept -> matchesDepartment(actorDept, dept))
                    .orElse(false);
        }
        if (ticket.getAssignedTeam() != null && departmentRepository != null) {
            return resolveDepartment(ticket.getAssignedTeam())
                    .map(dept -> matchesDepartment(actorDept, dept))
                    .orElse(false);
        }
        return false;
    }

    private void completeMockAssignment(Ticket ticket, User actor) {
        TicketStatus status = ticket.getStatus();
        if (status != TicketStatus.ASSIGNMENT_PENDING
                && status != TicketStatus.CLASSIFIED
                && status != TicketStatus.REOPENED) {
            return;
        }

        Department dept = null;
        if (ticket.getDepartmentId() != null && departmentRepository != null) {
            dept = departmentRepository.findById(ticket.getDepartmentId()).orElse(null);
        }
        if (dept == null && ticket.getAssignedTeam() != null && !ticket.getAssignedTeam().isBlank()) {
            dept = resolveDepartment(ticket.getAssignedTeam()).orElse(null);
        }
        if (dept != null) {
            ticket.setDepartmentId(dept.getId());
            ticket.setAssignedTeam(dept.getName());
        }

        User selectedResolver = selectLeastLoadedResolver(dept, ticket.getAssignedTeam());
        if (selectedResolver != null) {
            ticket.setAssignedUser(selectedResolver);
            ticket.setAssignedUserName(selectedResolver.getFullName());
        }
        ticket.setAssignedAt(Instant.now());

        User systemActor = actor != null ? actor : resolveSystemActor(ticket);
        String note = selectedResolver != null
                ? "Auto-assigned via mock assignment dispatch to " + selectedResolver.getUsername()
                : "Auto-assigned to department queue via mock assignment dispatch";

        if (stateMachineService != null) {
            ticket = stateMachineService.systemTransition(ticket, TicketStatus.ASSIGNED, systemActor, "INTEGRATION", note);
        } else {
            ticket.setStatus(TicketStatus.ASSIGNED);
            ticket = ticketRepository.save(ticket);
        }

        if (systemActor != null) {
            assignmentHistoryRepository.save(new TicketAssignmentHistory(
                    ticket,
                    ticket.getAssignedTeam(),
                    selectedResolver,
                    systemActor,
                    note
            ));
        }

        if (auditService != null) {
            auditService.logEvent("TICKET", ticket.getTicketNumber(), "ASSIGNMENT_CALLBACK_APPLIED",
                    systemActor != null ? systemActor.getUsername() : "SYSTEM", "INTEGRATION", null,
                    Map.of("assignedTeam", ticket.getAssignedTeam() != null ? ticket.getAssignedTeam() : "",
                            "assignedUsername", selectedResolver != null ? selectedResolver.getUsername() : ""));
        }

        if (notificationService != null) {
            notificationService.notifyTicketEvent(
                    "TICKET_ASSIGNED",
                    ticket,
                    "Ticket " + ticket.getTicketNumber() + " assigned",
                    selectedResolver != null
                            ? "Assigned to " + selectedResolver.getFullName()
                                    + " (" + (ticket.getAssignedTeam() != null ? ticket.getAssignedTeam() : "Department") + ")"
                            : "Assigned to " + (ticket.getAssignedTeam() != null ? ticket.getAssignedTeam() : "Department queue")
            );
        }

        log.info("Mock assignment completed for ticket [{}]: Department [{}], Team [{}], Assignee [{}]",
                ticket.getTicketNumber(), ticket.getDepartmentId(), ticket.getAssignedTeam(),
                selectedResolver != null ? selectedResolver.getUsername() : "UNASSIGNED");
    }

    private User selectLeastLoadedResolver(Department dept, String assignedTeam) {
        if (dept == null && (assignedTeam == null || assignedTeam.isBlank())) {
            return null;
        }
        List<User> candidates = userRepository.findAll().stream()
                .filter(u -> u.isActive() && !u.isLocked())
                .filter(u -> u.getRoles() != null && u.getRoles().contains(Role.ROLE_RESOLVER))
                .filter(u -> dept != null
                        ? matchesDepartment(u.getDepartment(), dept)
                        : matchesDepartmentReference(u.getDepartment(), assignedTeam))
                .toList();
        if (candidates.isEmpty()) {
            return null;
        }

        Map<Long, Long> activeLoadByUserId = new HashMap<>();
        List<Ticket> activeTickets = ticketRepository.findByStatusIn(ACTIVE_LOAD_STATUSES);
        if (activeTickets != null) {
            for (Ticket t : activeTickets) {
                if (t.getAssignedUser() != null && t.getAssignedUser().getId() != null) {
                    activeLoadByUserId.merge(t.getAssignedUser().getId(), 1L, Long::sum);
                }
            }
        }

        return candidates.stream()
                .min(Comparator
                        .comparingLong((User u) -> activeLoadByUserId.getOrDefault(u.getId(), 0L))
                        .thenComparing(u -> u.getUsername() != null ? u.getUsername().toLowerCase(Locale.ROOT) : ""))
                .orElse(null);
    }

    private User resolveSystemActor(Ticket ticket) {
        return userRepository.findByUsername("admin")
                .orElseGet(() -> userRepository.findAll().stream().findFirst().orElse(ticket.getRequester()));
    }

    private Optional<Department> resolveDepartment(String departmentRef) {
        if (departmentRepository == null || departmentRef == null || departmentRef.isBlank()) {
            return Optional.empty();
        }
        String trimmed = departmentRef.trim();
        Optional<Department> byCode = departmentRepository.findByCodeIgnoreCase(trimmed);
        if (byCode.isPresent()) {
            return byCode;
        }
        String aliasCode = resolveDepartmentAliasCode(trimmed);
        if (aliasCode != null) {
            Optional<Department> byAlias = departmentRepository.findByCodeIgnoreCase(aliasCode);
            if (byAlias.isPresent()) {
                return byAlias;
            }
        }
        Optional<Department> byName = departmentRepository.findByNameIgnoreCase(trimmed);
        if (byName.isPresent()) {
            return byName;
        }
        String nameAliasCode = resolveDepartmentAliasFromName(trimmed);
        if (nameAliasCode != null) {
            Optional<Department> byNameAlias = departmentRepository.findByCodeIgnoreCase(nameAliasCode);
            if (byNameAlias.isPresent()) {
                return byNameAlias;
            }
            String secondaryAlias = resolveDepartmentAliasCode(nameAliasCode);
            if (secondaryAlias != null) {
                return departmentRepository.findByCodeIgnoreCase(secondaryAlias);
            }
        }
        return Optional.empty();
    }

    private boolean matchesDepartment(String userDepartment, Department dept) {
        if (userDepartment == null || userDepartment.isBlank() || dept == null) {
            return false;
        }
        String normalized = userDepartment.trim();
        if (dept.getCode() != null && normalized.equalsIgnoreCase(dept.getCode())) {
            return true;
        }
        if (dept.getName() != null && normalized.equalsIgnoreCase(dept.getName())) {
            return true;
        }
        if (dept.getCode() != null) {
            String alias = resolveDepartmentAliasCode(dept.getCode());
            if (alias != null && normalized.equalsIgnoreCase(alias)) {
                return true;
            }
            String userAliasFromName = resolveDepartmentAliasFromName(normalized);
            if (userAliasFromName != null && (userAliasFromName.equalsIgnoreCase(dept.getCode())
                    || (alias != null && userAliasFromName.equalsIgnoreCase(alias)))) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesDepartmentReference(String userDepartment, String teamOrCode) {
        if (userDepartment == null || userDepartment.isBlank() || teamOrCode == null || teamOrCode.isBlank()) {
            return false;
        }
        String u = userDepartment.trim();
        String t = teamOrCode.trim();
        if (u.equalsIgnoreCase(t)) {
            return true;
        }
        String uAlias = resolveDepartmentAliasCode(u);
        if (uAlias != null && uAlias.equalsIgnoreCase(t)) {
            return true;
        }
        String tAlias = resolveDepartmentAliasCode(t);
        if (tAlias != null && tAlias.equalsIgnoreCase(u)) {
            return true;
        }
        String uFromName = resolveDepartmentAliasFromName(u);
        String tFromName = resolveDepartmentAliasFromName(t);
        String uCanonical = uFromName != null ? canonicalDepartmentCode(uFromName) : canonicalDepartmentCode(u);
        String tCanonical = tFromName != null ? canonicalDepartmentCode(tFromName) : canonicalDepartmentCode(t);
        return uCanonical.equalsIgnoreCase(tCanonical);
    }

    private static String canonicalDepartmentCode(String code) {
        return switch (code.toUpperCase(Locale.ROOT)) {
            case "PLATFORM_ENGINEERING", "ENG_CORE" -> "ENG_CORE";
            case "HR_FACILITIES", "HR_OPS" -> "HR_OPS";
            default -> code.toUpperCase(Locale.ROOT);
        };
    }

    private static String resolveDepartmentAliasCode(String value) {
        return switch (value.toUpperCase(Locale.ROOT)) {
            case "PLATFORM_ENGINEERING" -> "ENG_CORE";
            case "ENG_CORE" -> "PLATFORM_ENGINEERING";
            case "HR_FACILITIES" -> "HR_OPS";
            case "HR_OPS" -> "HR_FACILITIES";
            default -> null;
        };
    }

    private static String resolveDepartmentAliasFromName(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        if (normalized.equals("hr & facilities") || normalized.equals("hr operations")) {
            return "HR_OPS";
        }
        if (normalized.equals("engineering / platform core")) {
            return "ENG_CORE";
        }
        return null;
    }

    private <T> T runInRequiredTx(Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        return template.execute(status -> action.get());
    }

    private void materializeTicketForClient(Ticket ticket) {
        ticket.getId();
        ticket.getTicketNumber();
        ticket.getTitle();
        ticket.getDescription();
        ticket.getSubmissionType();
        ticket.getCategory();
        ticket.getAffectedService();
        ticket.getPriority();
        ticket.getDepartmentId();
        ticket.getResponseDeadline();
        ticket.getResolutionDeadline();
        ticket.getAssignedTeam();
        ticket.getAssignedUserName();
        ticket.getStatus();
    }

    private record DispatchPrep(
            Ticket ticket,
            String idempotencyKey,
            String actorUsername,
            String actorType,
            String actorRoles) {}

    private record ReassignPrep(Ticket ticket, String reassignKey, String assignedTeam) {}

    private TicketResponse toTicketResponse(Ticket ticket) {
        if (ticketService != null) {
            return ticketService.toResponse(ticket);
        }
        Department dept = (departmentRepository != null && ticket.getDepartmentId() != null)
                ? departmentRepository.findById(ticket.getDepartmentId()).orElse(null)
                : null;
        return TicketResponse.fromEntity(ticket, List.of(), dept);
    }

    private String serializeDispatchPayload(Ticket ticket, String idempotencyKey) {
        if (objectMapper == null) {
            return "{\"ticketNumber\":\"" + ticket.getTicketNumber() + "\",\"idempotencyKey\":\"" + idempotencyKey + "\"}";
        }
        try {
            return objectMapper.writeValueAsString(Map.of(
                    "ticketId", ticket.getId() != null ? ticket.getId() : 0L,
                    "ticketNumber", ticket.getTicketNumber(),
                    "priority", ticket.getPriority() != null ? ticket.getPriority().name() : "P3",
                    "departmentId", ticket.getDepartmentId() != null ? ticket.getDepartmentId() : 1L,
                    "idempotencyKey", idempotencyKey
            ));
        } catch (Exception e) {
            return "{}";
        }
    }

    /**
     * Retrieves chronological assignment and delegation history for a ticket.
     */
    @Transactional(readOnly = true)
    public List<AssignmentHistoryResponse> getAssignmentHistory(Long ticketId) {
        return assignmentHistoryRepository.findByTicketIdOrderByAssignedAtDesc(ticketId).stream()
                .map(h -> new AssignmentHistoryResponse(
                        h.getId(),
                        h.getTicket().getId(),
                        h.getTicket().getTicketNumber(),
                        h.getAssignedTeam(),
                        h.getAssignedUser() != null ? h.getAssignedUser().getUsername() : null,
                        h.getAssignedBy().getUsername(),
                        h.getReassignmentReason(),
                        h.getAssignedAt()
                ))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AssigneeOptionResponse> getAssignableUsers(Long departmentId) {
        Department filterDept = (departmentId != null && departmentRepository != null)
                ? departmentRepository.findById(departmentId).orElse(null)
                : null;

        return userRepository.findByActiveTrueOrderByFullNameAsc().stream()
                .filter(u -> {
                    Set<Role> roles = u.getRoles();
                    return roles != null && (roles.contains(Role.ROLE_RESOLVER)
                            || roles.contains(Role.ROLE_SUPPORT_AGENT)
                            || roles.contains(Role.ROLE_ADMINISTRATOR));
                })
                .filter(u -> filterDept == null || matchesDepartment(u.getDepartment(), filterDept))
                .map(u -> new AssigneeOptionResponse(
                        u.getId(),
                        u.getUsername(),
                        u.getFullName(),
                        u.getEmail(),
                        u.getEmployeeId(),
                        u.getDepartment()
                ))
                .toList();
    }

    private User resolveTargetUser(String rawIdentifier) {
        String key = rawIdentifier != null ? rawIdentifier.trim() : "";
        if (key.isEmpty()) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND, "Target user not found: " + rawIdentifier);
        }

        Optional<User> byUsernameIgnoreCase = userRepository.findByUsernameIgnoreCase(key);
        if (byUsernameIgnoreCase != null && byUsernameIgnoreCase.isPresent()) {
            return byUsernameIgnoreCase.get();
        }
        Optional<User> byExactUsername = userRepository.findByUsername(key);
        if (byExactUsername != null && byExactUsername.isPresent()) {
            return byExactUsername.get();
        }
        Optional<User> byEmail = userRepository.findByEmailIgnoreCase(key);
        if (byEmail != null && byEmail.isPresent()) {
            return byEmail.get();
        }
        Optional<User> byEmpId = userRepository.findByEmployeeIdIgnoreCase(key);
        if (byEmpId != null && byEmpId.isPresent()) {
            return byEmpId.get();
        }
        List<User> byFullName = userRepository.findByFullNameIgnoreCase(key);
        if (byFullName != null && !byFullName.isEmpty()) {
            if (byFullName.size() == 1) {
                return byFullName.get(0);
            }
            List<User> activeMatches = byFullName.stream().filter(User::isActive).toList();
            if (activeMatches.size() == 1) {
                return activeMatches.get(0);
            }
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "Multiple users match '" + key + "'; specify username, email, or employee ID");
        }
        throw new BusinessException(ErrorCode.USER_NOT_FOUND, "Target user not found: " + rawIdentifier);
    }
}
