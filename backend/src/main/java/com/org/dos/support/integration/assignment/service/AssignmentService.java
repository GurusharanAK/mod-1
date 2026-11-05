package com.org.dos.support.integration.assignment.service;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.assignment.client.AssignmentClient;
import com.org.dos.support.integration.assignment.client.AssignmentDispatchResult;
import com.org.dos.support.integration.assignment.dto.AssignmentCallbackRequest;
import com.org.dos.support.integration.assignment.dto.AssignmentHistoryResponse;
import com.org.dos.support.integration.assignment.dto.EscalateTicketRequest;
import com.org.dos.support.integration.assignment.dto.ReassignTicketRequest;
import com.org.dos.support.integration.model.ProcessedWebhookEvent;
import com.org.dos.support.integration.model.TicketAssignmentHistory;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Service orchestrating ticket assignment, external system dispatch, webhook processing,
 * reassignment, and SLA escalation handling.
 * Traceability: FR-11, FR-12, FR-17, §8
 */
@Service
public class AssignmentService {

    private static final Logger log = LoggerFactory.getLogger(AssignmentService.class);

    private final TicketRepository ticketRepository;
    private final UserRepository userRepository;
    private final TicketAssignmentHistoryRepository assignmentHistoryRepository;
    private final ProcessedWebhookEventRepository webhookEventRepository;
    private final AssignmentClient assignmentClient;
    private final IntegrationRetryService retryService;
    private final TicketStateMachineService stateMachineService;

    public AssignmentService(
            TicketRepository ticketRepository,
            UserRepository userRepository,
            TicketAssignmentHistoryRepository assignmentHistoryRepository,
            ProcessedWebhookEventRepository webhookEventRepository,
            AssignmentClient assignmentClient,
            IntegrationRetryService retryService,
            TicketStateMachineService stateMachineService) {
        this.ticketRepository = ticketRepository;
        this.userRepository = userRepository;
        this.assignmentHistoryRepository = assignmentHistoryRepository;
        this.webhookEventRepository = webhookEventRepository;
        this.assignmentClient = assignmentClient;
        this.retryService = retryService;
        this.stateMachineService = stateMachineService;
    }

    /**
     * Dispatches a classified ticket to the external Assignment System (FR-11).
     */
    @Transactional
    public AssignmentDispatchResult dispatchTicket(Long ticketId, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        String idempotencyKey = "ASSIGN-" + ticket.getTicketNumber();

        try {
            AssignmentDispatchResult result = assignmentClient.dispatchTicket(ticket, idempotencyKey);
            log.info("Dispatched ticket [{}] to Assignment System: {}", ticket.getTicketNumber(), result.externalTrackingId());
            return result;
        } catch (Exception ex) {
            log.error("Failed to dispatch ticket [{}] to Assignment System: {}", ticket.getTicketNumber(), ex.getMessage());
            retryService.recordFailure(ticket, "ASSIGNMENT_SYSTEM", "DISPATCH", "{}", ex.getMessage());
            return new AssignmentDispatchResult(false, null, "Failed, queued for retry: " + ex.getMessage());
        }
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
        ticket.setAssignedUser(assignedUser);
        ticket.setAssignedUserName(assignedUser != null ? assignedUser.getFullName() : request.assignedUsername());
        ticket.setAssignedAt(Instant.now());

        // 5. State Transition to ASSIGNED if currently TRIAGED or NEW
        if (ticket.getStatus() == TicketStatus.TRIAGED || ticket.getStatus() == TicketStatus.NEW) {
            ticket.setStatus(TicketStatus.ASSIGNED);
        }
        ticketRepository.save(ticket);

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
    @Transactional
    public void reassignTicket(Long ticketId, ReassignTicketRequest request, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        User targetUser = null;
        if (request.targetUsername() != null && !request.targetUsername().isBlank()) {
            targetUser = userRepository.findByUsername(request.targetUsername())
                    .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "Target user not found: " + request.targetUsername()));
            ticket.setAssignedUser(targetUser);
            ticket.setAssignedUserName(targetUser.getFullName());
        }

        if (request.assignedTeam() != null && !request.assignedTeam().isBlank()) {
            ticket.setAssignedTeam(request.assignedTeam());
        }

        if (request.targetDepartmentId() != null) {
            ticket.setDepartmentId(request.targetDepartmentId());
        }

        ticket.setAssignedAt(Instant.now());
        ticketRepository.save(ticket);

        TicketAssignmentHistory history = new TicketAssignmentHistory(
                ticket,
                ticket.getAssignedTeam(),
                targetUser,
                actor,
                request.reason()
        );
        assignmentHistoryRepository.save(history);

        log.info("Ticket [{}] reassigned by [{}] to team [{}] user [{}]. Reason: {}",
                ticket.getTicketNumber(), actor.getUsername(), ticket.getAssignedTeam(), ticket.getAssignedUserName(), request.reason());
    }

    /**
     * Escalates a ticket due to SLA risk or operational bottleneck (FR-17).
     */
    @Transactional
    public void escalateTicket(Long ticketId, EscalateTicketRequest request, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        ticket.setSlaAtRisk(true);
        if (request.newPriority() != null) {
            log.info("Escalating priority of ticket [{}] from [{}] to [{}]", ticket.getTicketNumber(), ticket.getPriority(), request.newPriority());
            ticket.setPriority(request.newPriority());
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

        log.info("Ticket [{}] escalated by [{}]. Reason: {}", ticket.getTicketNumber(), actor.getUsername(), request.escalationReason());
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
}
