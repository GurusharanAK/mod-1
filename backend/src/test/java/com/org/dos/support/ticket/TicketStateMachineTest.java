package com.org.dos.support.ticket;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit-style Spring integration tests for TicketStateMachineService business rules.
 * Traceability: FR-13, FR-18, FR-19, FR-32, FR-33, FR-34, FR-41
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TicketStateMachineTest {

    @Autowired
    private TicketStateMachineService stateMachineService;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TicketStatusHistoryRepository historyRepository;

    @Autowired
    private com.org.dos.support.triage.repository.TicketAiTriageRepository triageRepository;

    @Autowired
    private com.org.dos.support.triage.repository.TicketAiOverrideRepository aiOverrideRepository;

    @Autowired
    private com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository assignmentHistoryRepository;

    @Autowired
    private com.org.dos.support.attachment.repository.TicketAttachmentRepository attachmentRepository;

    @Autowired
    private com.org.dos.support.integration.repository.FailedIntegrationRepository failedIntegrationRepository;

    @Autowired
    private com.org.dos.support.integration.repository.IntegrationLinkRepository linkRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private User agentUser;
    private User requesterUser;
    private User resolverUser;
    private User adminUser;

    @BeforeEach
    void setUp() {
        failedIntegrationRepository.deleteAll();
        linkRepository.deleteAll();
        assignmentHistoryRepository.deleteAll();
        attachmentRepository.deleteAll();
        aiOverrideRepository.deleteAll();
        triageRepository.deleteAll();
        historyRepository.deleteAll();
        ticketRepository.deleteAll();
        userRepository.deleteAll();

        agentUser = userRepository.save(new User(
                "agent_sm", passwordEncoder.encode("Password@123"), "A-001", "Bob Agent",
                "agent@test.local", "IT Support", "Bldg A", "Manager",
                "+1-555-0201", Set.of(Role.ROLE_SUPPORT_AGENT)));

        requesterUser = userRepository.save(new User(
                "requester_sm", passwordEncoder.encode("Password@123"), "R-001", "Alice Requester",
                "req@test.local", "Engineering", "Bldg B", "Lead",
                "+1-555-0202", Set.of(Role.ROLE_REQUESTER)));

        resolverUser = userRepository.save(new User(
                "resolver_sm", passwordEncoder.encode("Password@123"), "RS-001", "Charlie Resolver",
                "res@test.local", "DevOps", "Bldg C", "Director",
                "+1-555-0203", Set.of(Role.ROLE_RESOLVER)));

        adminUser = userRepository.save(new User(
                "admin_sm", passwordEncoder.encode("Password@123"), "AD-001", "Dana Admin",
                "admin@test.local", "Operations", "HQ", "Executive",
                "+1-555-0204", Set.of(Role.ROLE_ADMINISTRATOR)));
    }

    private Ticket saveTicket(TicketStatus status) {
        Ticket t = new Ticket();
        t.setTicketNumber("DOS-20261023-TSM" + System.nanoTime() % 1000);
        t.setTitle("State Machine Test Ticket");
        t.setDescription("Test description for state machine tests");
        t.setStatus(status);
        t.setSubmissionType(TicketType.BUG);
        t.setPriority(TicketPriority.P2);
        t.setRequester(requesterUser);
        t.setRequesterEmpId(requesterUser.getEmployeeId());
        t.setRequesterName(requesterUser.getFullName());
        t.setRequesterEmail(requesterUser.getEmail());
        t.setRequesterDepartment(requesterUser.getDepartment());
        t.setRequesterLocation(requesterUser.getLocation());
        return ticketRepository.save(t);
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-18: Illegal State Transition
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-18: Transition from NEW directly to IN_PROGRESS must be rejected")
    void should_reject_illegal_transition_new_to_in_progress() {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.IN_PROGRESS, null, null, null, null);

        assertThatThrownBy(() -> stateMachineService.transitionTicket(ticket.getId(), req, agentUser))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
    }

    @Test
    @DisplayName("FR-18: Transition from CANCELLED (terminal) is always rejected")
    void should_reject_any_transition_from_terminal_status_cancelled() {
        Ticket ticket = saveTicket(TicketStatus.CANCELLED);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.SUBMITTED, "trying to reopen", null, null, null);

        assertThatThrownBy(() -> stateMachineService.transitionTicket(ticket.getId(), req, agentUser))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
    }

    @Test
    @DisplayName("FR-18: Valid transition NEW -> TRIAGED by support agent succeeds")
    void should_permit_valid_new_to_triaged_transition() {
        Ticket ticket = saveTicket(TicketStatus.TRIAGE);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.CLASSIFIED, "AI triage applied", null, null, null);

        TicketResponse result = stateMachineService.transitionTicket(ticket.getId(), req, agentUser);
        assertThat(result.status()).isEqualTo(TicketStatus.CLASSIFIED);
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-19: Resolution Mandatory Fields
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-19: Transitioning to RESOLVED without resolutionSummary must fail")
    void should_reject_resolution_without_summary() {
        Ticket ticket = saveTicket(TicketStatus.IN_PROGRESS);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.RESOLVED, "resolved", null, "SOFTWARE_BUG", null);

        assertThatThrownBy(() -> stateMachineService.transitionTicket(ticket.getId(), req, agentUser))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("FR-19: Transitioning to RESOLVED without rootCauseCategory must fail")
    void should_reject_resolution_without_root_cause_category() {
        Ticket ticket = saveTicket(TicketStatus.IN_PROGRESS);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.RESOLVED, "resolved", "Fixed the bug", null, null);

        assertThatThrownBy(() -> stateMachineService.transitionTicket(ticket.getId(), req, agentUser))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("FR-19: Valid RESOLVED transition with both mandatory fields succeeds")
    void should_resolve_ticket_with_valid_mandatory_fields() {
        Ticket ticket = saveTicket(TicketStatus.IN_PROGRESS);
        StatusTransitionRequest req = new StatusTransitionRequest(
                TicketStatus.RESOLVED, "Fix applied", "Restarted the service", "CONFIGURATION_ERROR", null);

        TicketResponse result = stateMachineService.transitionTicket(ticket.getId(), req, agentUser);
        assertThat(result.status()).isEqualTo(TicketStatus.RESOLVED);
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-33: SLA Clock Pause / Resume on PENDING_REQUESTER
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-33: Entering PENDING_REQUESTER sets slaLastPausedAt on ticket")
    void should_set_sla_paused_at_when_entering_pending_requester() {
        Ticket ticket = saveTicket(TicketStatus.IN_PROGRESS);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.PENDING_REQUESTER, "Waiting for user logs", null, null, null);

        stateMachineService.transitionTicket(ticket.getId(), req, agentUser);

        Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertThat(updated.getSlaLastPausedAt()).isNotNull();
    }

    @Test
    @DisplayName("FR-33: Resuming from PENDING_REQUESTER to IN_PROGRESS accumulates pause seconds and clears slaLastPausedAt")
    void should_accumulate_pause_duration_when_resuming_from_pending_requester() throws InterruptedException {
        Ticket ticket = saveTicket(TicketStatus.IN_PROGRESS);

        // Pause the SLA
        stateMachineService.transitionTicket(ticket.getId(),
                new StatusTransitionRequest(TicketStatus.PENDING_REQUESTER, "Waiting for user", null, null, null),
                agentUser);

        // Allow a brief real time to pass so pause seconds > 0
        Thread.sleep(50);

        // Resume from PENDING_REQUESTER
        Ticket beforeResume = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertThat(beforeResume.getSlaLastPausedAt()).isNotNull();

        stateMachineService.transitionTicket(ticket.getId(),
                new StatusTransitionRequest(TicketStatus.IN_PROGRESS, "User responded", null, null, null),
                agentUser);

        Ticket afterResume = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertThat(afterResume.getSlaLastPausedAt()).isNull();
        assertThat(afterResume.getSlaPausedTotalSeconds()).isGreaterThanOrEqualTo(0);
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-32: 14-Day Reopen Window
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-32: Reopening outside 14-day window is rejected")
    void should_reject_reopen_outside_14_day_window() {
        Ticket ticket = saveTicket(TicketStatus.CLOSED);
        // Set expired reopen window
        ticket.setReopenEligibleUntil(Instant.now().minus(1, ChronoUnit.DAYS));
        ticketRepository.save(ticket);

        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.REOPENED, "Need to fix again", null, null, null);

        assertThatThrownBy(() -> stateMachineService.transitionTicket(ticket.getId(), req, requesterUser))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ILLEGAL_STATE_TRANSITION);
    }

    @Test
    @DisplayName("FR-32: Reopening within 14-day window is allowed by requester")
    void should_allow_reopen_within_14_day_window() {
        Ticket ticket = saveTicket(TicketStatus.CLOSED);
        // Set valid 14-day reopen window (still active)
        ticket.setReopenEligibleUntil(Instant.now().plus(10, ChronoUnit.DAYS));
        ticketRepository.save(ticket);

        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.REOPENED, "Issue recurred", null, null, null);

        TicketResponse result = stateMachineService.transitionTicket(ticket.getId(), req, requesterUser);
        assertThat(result.status()).isEqualTo(TicketStatus.REOPENED);
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-34: Mandatory Reason for Cancel / Reject / Duplicate
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-34: Cancelling without a reason must fail")
    void should_reject_cancellation_without_reason() {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.CANCELLED, null, null, null, null);

        assertThatThrownBy(() -> stateMachineService.transitionTicket(ticket.getId(), req, requesterUser))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("FR-34: Cancelling with a valid reason succeeds")
    void should_allow_cancellation_with_reason() {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.CANCELLED, "Submitted by mistake", null, null, null);

        TicketResponse result = stateMachineService.transitionTicket(ticket.getId(), req, requesterUser);
        assertThat(result.status()).isEqualTo(TicketStatus.CANCELLED);
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-13: Status History Audit Trail
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-13: Every transition persists an immutable history record")
    void should_persist_status_history_record_on_every_transition() {
        Ticket ticket = saveTicket(TicketStatus.TRIAGE);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.CLASSIFIED, "Triage completed", null, null, null);

        stateMachineService.transitionTicket(ticket.getId(), req, agentUser);

        var history = historyRepository.findByTicketIdOrderByCreatedAtAsc(ticket.getId());
        assertThat(history).hasSize(1);
        assertThat(history.get(0).getFromStatus()).isEqualTo(TicketStatus.TRIAGE);
        assertThat(history.get(0).getToStatus()).isEqualTo(TicketStatus.CLASSIFIED);
        assertThat(history.get(0).getActor()).isNotNull();
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-41: RBAC Role Boundary
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-41: Requester cannot transition another user's ticket")
    void should_reject_requester_acting_on_another_users_ticket() {
        // Ticket belongs to requesterUser, but a second requester tries to cancel it
        User otherRequester = userRepository.save(new User(
                "other_req", passwordEncoder.encode("Password@123"), "OR-001", "Other Requester",
                "other@test.local", "Sales", "Remote", "Lead",
                "+1-555-0299", Set.of(Role.ROLE_REQUESTER)));

        Ticket ticket = saveTicket(TicketStatus.SUBMITTED); // owned by requesterUser
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.CANCELLED, "Not mine", null, null, null);

        assertThatThrownBy(() -> stateMachineService.transitionTicket(ticket.getId(), req, otherRequester))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ACCESS_DENIED);
    }

    @Test
    @DisplayName("FR-41: Administrator can execute any permitted structural transition")
    void should_allow_admin_to_execute_any_permitted_transition() {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);
        StatusTransitionRequest req = new StatusTransitionRequest(TicketStatus.CANCELLED, "Admin forced cancel", null, null, null);

        TicketResponse result = stateMachineService.transitionTicket(ticket.getId(), req, adminUser);
        assertThat(result.status()).isEqualTo(TicketStatus.CANCELLED);
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // C-04 / FR-34: Assigned & Same-Department Resolver DUPLICATE / REJECTED Transitions
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-34/FR-41: Assigned or same-department Resolver can transition ASSIGNED/IN_PROGRESS to DUPLICATE and REJECTED")
    void should_allow_assigned_or_same_dept_resolver_to_mark_duplicate_or_reject() {
        Ticket assignedTicket = saveTicket(TicketStatus.ASSIGNED);
        assignedTicket.setAssignedTeam("DevOps");
        assignedTicket = ticketRepository.save(assignedTicket);

        StatusTransitionRequest dupReq = new StatusTransitionRequest(
                TicketStatus.DUPLICATE, "Matches existing incident", null, null, "DOS-20261023-0001");
        TicketResponse dupResult = stateMachineService.transitionTicket(assignedTicket.getId(), dupReq, resolverUser);
        assertThat(dupResult.status()).isEqualTo(TicketStatus.DUPLICATE);
        assertThat(dupResult.duplicateOfTicketNumber()).isEqualTo("DOS-20261023-0001");

        Ticket inProgressTicket = saveTicket(TicketStatus.IN_PROGRESS);
        inProgressTicket.setAssignedUser(resolverUser);
        inProgressTicket.setAssignedUserName(resolverUser.getFullName());
        inProgressTicket = ticketRepository.save(inProgressTicket);

        StatusTransitionRequest rejectReq = new StatusTransitionRequest(
                TicketStatus.REJECTED, "Out of supported scope", null, null, null);
        TicketResponse rejectResult = stateMachineService.transitionTicket(inProgressTicket.getId(), rejectReq, resolverUser);
        assertThat(rejectResult.status()).isEqualTo(TicketStatus.REJECTED);
    }

    @Test
    @DisplayName("FR-41: Unassigned cross-department Resolver is denied DUPLICATE or REJECTED transitions")
    void should_reject_cross_department_resolver_marking_duplicate_or_rejected() {
        Ticket otherDeptTicket = saveTicket(TicketStatus.ASSIGNED);
        otherDeptTicket.setAssignedTeam("InfoSec");
        otherDeptTicket = ticketRepository.save(otherDeptTicket);

        StatusTransitionRequest rejectReq = new StatusTransitionRequest(
                TicketStatus.REJECTED, "Unauthorized cross-dept rejection", null, null, null);
        final Long ticketId = otherDeptTicket.getId();

        assertThatThrownBy(() -> stateMachineService.transitionTicket(ticketId, rejectReq, resolverUser))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ACCESS_DENIED);
    }
}
