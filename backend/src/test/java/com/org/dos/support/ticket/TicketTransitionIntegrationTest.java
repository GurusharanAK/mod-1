package com.org.dos.support.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end integration test for the TicketTransitionController state machine endpoints.
 * Traceability: FR-13, FR-18, FR-19, FR-32, FR-33, FR-34, FR-41
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TicketTransitionIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private TicketStatusHistoryRepository historyRepository;
    @Autowired private com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository assignmentHistoryRepository;
    @Autowired private com.org.dos.support.attachment.repository.TicketAttachmentRepository attachmentRepository;
    @Autowired private com.org.dos.support.triage.repository.TicketAiOverrideRepository aiOverrideRepository;
    @Autowired private com.org.dos.support.triage.repository.TicketAiTriageRepository triageRepository;
    @Autowired private com.org.dos.support.integration.repository.FailedIntegrationRepository failedIntegrationRepository;
    @Autowired private com.org.dos.support.integration.repository.IntegrationLinkRepository linkRepository;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private PasswordEncoder passwordEncoder;

    private User agent;
    private User requester;
    private String agentToken;
    private String requesterToken;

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
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        agent = userRepository.save(new User(
                "ti_agent", passwordEncoder.encode("Password@123"), "TI-A01", "Bob Agent",
                "ti.agent@test.local", "IT Support", "Bldg A", "Mgr",
                "+1-555-0300", Set.of(Role.ROLE_SUPPORT_AGENT)));

        requester = userRepository.save(new User(
                "ti_requester", passwordEncoder.encode("Password@123"), "TI-R01", "Alice Requester",
                "ti.req@test.local", "Engineering", "Bldg B", "Lead",
                "+1-555-0301", Set.of(Role.ROLE_REQUESTER)));

        agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(agent);
        requesterToken = "Bearer " + jwtTokenProvider.generateAccessToken(requester);
    }

    private Ticket saveTicket(TicketStatus status) {
        Ticket t = new Ticket();
        t.setTicketNumber("DOS-20261023-TI" + System.nanoTime() % 9999);
        t.setTitle("Integration Test Ticket");
        t.setDescription("Integration test description");
        t.setStatus(status);
        t.setSubmissionType(TicketType.BUG);
        t.setPriority(TicketPriority.P2);
        t.setRequester(requester);
        t.setRequesterEmpId(requester.getEmployeeId());
        t.setRequesterName(requester.getFullName());
        t.setRequesterEmail(requester.getEmail());
        t.setRequesterDepartment(requester.getDepartment());
        t.setRequesterLocation(requester.getLocation());
        return ticketRepository.save(t);
    }

    private String transitionJson(TicketStatus target, String reason, String resolution, String rootCause) throws Exception {
        StatusTransitionRequest req = new StatusTransitionRequest(target, reason, resolution, rootCause, null);
        return objectMapper.writeValueAsString(req);
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-18: Permitted transitions via REST
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-18: Agent can transition TRIAGE -> CLASSIFIED via POST /transitions returns 200 with updated status")
    void should_transition_new_to_triaged_via_rest() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.TRIAGE);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.CLASSIFIED, "AI classified successfully", null, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CLASSIFIED")));
    }

    @Test
    @DisplayName("FR-18: Illegal transition returns 400 with ILLEGAL_STATE_TRANSITION error code")
    void should_return_400_for_illegal_transition() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.RESOLVED, null, null, null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("ILLEGAL_STATE_TRANSITION")));
    }

    @Test
    @DisplayName("FR-18: Unauthenticated request to /transitions returns 401")
    void should_return_401_for_unauthenticated_transition_request() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.TRIAGE);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.CLASSIFIED, "test", null, null)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("FR-18: Missing targetStatus in body returns 400 VALIDATION_FAILED")
    void should_return_400_when_target_status_missing() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"no target\"}"))
                .andExpect(status().isBadRequest());
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-19: Resolution fields via REST
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-19: Resolving with both mandatory fields via REST succeeds")
    void should_resolve_ticket_with_all_required_fields_via_rest() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.IN_PROGRESS);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.RESOLVED, "Resolved", "Restarted the service", "CONFIGURATION_ERROR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("RESOLVED")));
    }

    @Test
    @DisplayName("FR-19: Resolving without resolutionSummary returns 400 VALIDATION_FAILED")
    void should_reject_resolution_without_summary_via_rest() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.IN_PROGRESS);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.RESOLVED, "Resolved", null, "SOFTWARE_BUG")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")));
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-34: Cancellation reason via REST
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-34: Cancelling without reason via REST returns 400")
    void should_reject_cancellation_without_reason_via_rest() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", requesterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.CANCELLED, null, null, null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")));
    }

    @Test
    @DisplayName("FR-34: Cancelling with a reason via REST succeeds and returns CANCELLED")
    void should_cancel_ticket_with_reason_via_rest() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", requesterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.CANCELLED, "Submitted by mistake", null, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("CANCELLED")));
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-32: Reopen window via REST
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-32: Reopen outside 14-day window returns 400 ILLEGAL_STATE_TRANSITION")
    void should_reject_reopen_beyond_14_day_window_via_rest() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.CLOSED);
        ticket.setReopenEligibleUntil(Instant.now().minus(1, ChronoUnit.DAYS));
        ticketRepository.save(ticket);

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", requesterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.REOPENED, "Need to fix again", null, null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("ILLEGAL_STATE_TRANSITION")));
    }

    // ──────────────────────────────────────────────────────────────────────────────
    // FR-13: Ticket history endpoint via REST
    // ──────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("FR-13: GET /history returns empty list when no transitions occurred")
    void should_return_empty_history_for_new_ticket() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.SUBMITTED);

        mockMvc.perform(get("/api/v1/tickets/{id}/history", ticket.getId())
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("FR-13: GET /history returns chronological list after one transition")
    void should_return_transition_history_after_transition() throws Exception {
        Ticket ticket = saveTicket(TicketStatus.TRIAGE);

        // Execute a transition first
        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticket.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transitionJson(TicketStatus.CLASSIFIED, "Triage complete", null, null)))
                .andExpect(status().isOk());

        // Then verify history
        mockMvc.perform(get("/api/v1/tickets/{id}/history", ticket.getId())
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].fromStatus", is("TRIAGE")))
                .andExpect(jsonPath("$[0].toStatus", is("CLASSIFIED")))
                .andExpect(jsonPath("$[0].actorName", notNullValue()))
                .andExpect(jsonPath("$[0].createdAt", notNullValue()));
    }

    @Test
    @DisplayName("FR-13: GET /history for non-existent ticket ID returns 404")
    void should_return_404_for_history_of_nonexistent_ticket() throws Exception {
        mockMvc.perform(get("/api/v1/tickets/{id}/history", 999999L)
                        .header("Authorization", agentToken))
                .andExpect(status().isNotFound());
    }
}
