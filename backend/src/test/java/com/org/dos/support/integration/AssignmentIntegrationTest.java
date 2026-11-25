package com.org.dos.support.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.integration.assignment.dto.AssignmentCallbackRequest;
import com.org.dos.support.integration.assignment.dto.EscalateTicketRequest;
import com.org.dos.support.integration.assignment.dto.ReassignTicketRequest;
import com.org.dos.support.integration.model.TicketAssignmentHistory;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.integration.assignment.security.AssignmentWebhookSecurityService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end integration tests for Assignment System webhook callbacks, reassignment,
 * escalation, and idempotency key handling.
 * Traceability: FR-11, FR-12, FR-17, §8.1
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AssignmentIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TicketAssignmentHistoryRepository assignmentHistoryRepository;

    @Autowired
    private ProcessedWebhookEventRepository webhookEventRepository;

    @Autowired
    private AssignmentWebhookSecurityService webhookSecurityService;

    private User requester;
    private User agent;
    private User resolver;
    private User admin;
    private Ticket ticket;

    @BeforeEach
    void setUp() {
        requester = userRepository.findByUsername("requester").orElseGet(() ->
                userRepository.save(new User("requester", "hash", "EMP-100", "Alice", "alice@dos.local",
                        "Eng", "HQ", "Lead", "123", Set.of(Role.ROLE_REQUESTER))));

        agent = userRepository.findByUsername("agent").orElseGet(() ->
                userRepository.save(new User("agent", "hash", "EMP-200", "Bob", "agent@dos.local",
                        "Support", "HQ", "Mgr", "456", Set.of(Role.ROLE_SUPPORT_AGENT))));

        resolver = userRepository.findByUsername("resolver").orElseGet(() ->
                userRepository.save(new User("resolver", "hash", "EMP-300", "Charlie", "charlie@dos.local",
                        "Engineering", "HQ", "Engineer", "789", Set.of(Role.ROLE_RESOLVER))));

        admin = userRepository.findByUsername("admin").orElseGet(() ->
                userRepository.save(new User("admin", "hash", "EMP-999", "Admin Dave", "admin@dos.local",
                        "IT", "HQ", "Director", "999", Set.of(Role.ROLE_ADMINISTRATOR))));

        ticket = new Ticket(
                "DOS-20261026-0001",
                "Database Connection Pooling Alert",
                "Connection pool exhausted on prod DB replica",
                TicketType.INCIDENT,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName()
        );
        ticket.setStatus(TicketStatus.CLASSIFIED);
        ticket.setPriority(TicketPriority.P2);
        ticket = ticketRepository.save(ticket);
    }

    @Test
    @DisplayName("FR-12: Inbound webhook callback assigns ticket and transitions status to ASSIGNED")
    void shouldProcessAssignmentWebhookCallback() throws Exception {
        AssignmentCallbackRequest request = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "Database Reliability Team",
                resolver.getUsername(),
                "Assigned to Senior DBA on-call",
                Instant.now()
        );
        long timestamp = Instant.now().getEpochSecond();
        String rawBody = objectMapper.writeValueAsString(request);
        String signature = webhookSecurityService.computeHmacSha256(String.valueOf(timestamp), rawBody);

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .header("Idempotency-Key", "WH-KEY-001")
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACKNOWLEDGED")))
                .andExpect(jsonPath("$.ticketNumber", is(ticket.getTicketNumber())));

        // Verify ticket status and assignment
        Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNED, updated.getStatus());
        assertEquals("Database Reliability Team", updated.getAssignedTeam());
        assertEquals(resolver.getId(), updated.getAssignedUser().getId());

        // Verify assignment history record created
        List<TicketAssignmentHistory> history = assignmentHistoryRepository.findByTicketIdOrderByAssignedAtDesc(ticket.getId());
        assertFalse(history.isEmpty());
        assertEquals("Database Reliability Team", history.get(0).getAssignedTeam());
        assertEquals("Assigned to Senior DBA on-call", history.get(0).getReassignmentReason());

        // Verify idempotency record saved
        assertTrue(webhookEventRepository.existsByIdempotencyKey("WH-KEY-001"));
    }

    @Test
    @DisplayName("FR-12: Duplicate webhook with same Idempotency-Key is handled idempotently without error")
    void shouldHandleDuplicateWebhookIdempotently() throws Exception {
        AssignmentCallbackRequest request = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "Platform Team",
                resolver.getUsername(),
                "First call",
                Instant.now()
        );
        long timestamp = Instant.now().getEpochSecond();
        String rawBody = objectMapper.writeValueAsString(request);
        String signature = webhookSecurityService.computeHmacSha256(String.valueOf(timestamp), rawBody);

        // 1st call
        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .header("Idempotency-Key", "WH-DUPLICATE-KEY")
                        .content(rawBody))
                .andExpect(status().isOk());

        int historyCountAfterFirst = assignmentHistoryRepository.findByTicketIdOrderByAssignedAtDesc(ticket.getId()).size();

        // 2nd call with identical key
        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .header("Idempotency-Key", "WH-DUPLICATE-KEY")
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACKNOWLEDGED")));

        // Verify history count did not increment
        int historyCountAfterSecond = assignmentHistoryRepository.findByTicketIdOrderByAssignedAtDesc(ticket.getId()).size();
        assertEquals(historyCountAfterFirst, historyCountAfterSecond);
    }

    @Test
    @DisplayName("F-05: Webhook callback rejected with 401 when X-Signature or X-Timestamp header is missing")
    void shouldRejectWebhookWhenSignatureMissing() throws Exception {
        AssignmentCallbackRequest request = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "Database Reliability Team",
                resolver.getUsername(),
                "Missing signature test",
                Instant.now()
        );

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "WH-MISSING-SIG")
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("F-05: Webhook callback rejected with 401 when signature is invalid")
    void shouldRejectWebhookWhenSignatureInvalid() throws Exception {
        AssignmentCallbackRequest request = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "Database Reliability Team",
                resolver.getUsername(),
                "Invalid signature test",
                Instant.now()
        );
        long timestamp = Instant.now().getEpochSecond();
        String rawBody = objectMapper.writeValueAsString(request);

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "sha256=0000000000000000000000000000000000000000000000000000000000000000")
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("INVALID_SIGNATURE")));
    }

    @Test
    @DisplayName("F-05: Webhook callback rejected with 401 when timestamp is expired (replay attack)")
    void shouldRejectWebhookWhenTimestampExpired() throws Exception {
        AssignmentCallbackRequest request = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "Database Reliability Team",
                resolver.getUsername(),
                "Expired timestamp test",
                Instant.now()
        );
        long expiredTimestamp = Instant.now().getEpochSecond() - 3600; // 1 hour ago (tolerance is 300s)
        String rawBody = objectMapper.writeValueAsString(request);
        String signature = webhookSecurityService.computeHmacSha256(String.valueOf(expiredTimestamp), rawBody);

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", String.valueOf(expiredTimestamp))
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("WEBHOOK_REPLAY_DETECTED")));
    }

    @Test
    @DisplayName("F-05: Webhook callback rejected with 401 when timestamp is too far in future")
    void shouldRejectWebhookWhenTimestampInFuture() throws Exception {
        AssignmentCallbackRequest request = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "Database Reliability Team",
                resolver.getUsername(),
                "Future timestamp test",
                Instant.now()
        );
        long futureTimestamp = Instant.now().getEpochSecond() + 3600; // 1 hour into future
        String rawBody = objectMapper.writeValueAsString(request);
        String signature = webhookSecurityService.computeHmacSha256(String.valueOf(futureTimestamp), rawBody);

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", String.valueOf(futureTimestamp))
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("WEBHOOK_REPLAY_DETECTED")));
    }

    @Test
    @DisplayName("F-05: Webhook callback rejected with 401 when payload is tampered after signing")
    void shouldRejectWebhookWhenPayloadTampered() throws Exception {
        AssignmentCallbackRequest request = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "Database Reliability Team",
                resolver.getUsername(),
                "Original reason",
                Instant.now()
        );
        long timestamp = Instant.now().getEpochSecond();
        String originalBody = objectMapper.writeValueAsString(request);
        String signature = webhookSecurityService.computeHmacSha256(String.valueOf(timestamp), originalBody);

        String tamperedBody = originalBody.replace("Original reason", "Tampered reason");

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", String.valueOf(timestamp))
                        .content(tamperedBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("INVALID_SIGNATURE")));
    }

    @Test
    @DisplayName("FR-17: Support agent or resolver can reassign ticket with mandatory reason")
    void shouldAllowAgentToReassignTicket() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(agent);

        ReassignTicketRequest reassignReq = new ReassignTicketRequest(
                1L,
                resolver.getUsername(),
                "Core Infrastructure",
                "Reassigning to tier-2 network specialist"
        );

        mockMvc.perform(post("/api/v1/assignments/" + ticket.getId() + "/reassign")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reassignReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("REASSIGNED")));

        Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals("Core Infrastructure", updated.getAssignedTeam());
        assertEquals(resolver.getId(), updated.getAssignedUser().getId());

        // Verify history query endpoint
        mockMvc.perform(get("/api/v1/assignments/" + ticket.getId() + "/history")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(1))))
                .andExpect(jsonPath("$[0].reassignmentReason", is("Reassigning to tier-2 network specialist")));
    }

    @Test
    @DisplayName("FR-17: Escalation flags SLA risk and updates priority")
    void shouldAllowEscalatingTicket() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(resolver);

        EscalateTicketRequest escalateReq = new EscalateTicketRequest(
                "Impacting multiple business units during month-end close",
                TicketPriority.P1
        );

        mockMvc.perform(post("/api/v1/assignments/" + ticket.getId() + "/escalate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(escalateReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ESCALATED")));

        Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertTrue(updated.isSlaAtRisk());
        assertEquals(TicketPriority.P1, updated.getPriority());
    }

    @Test
    @DisplayName("FR-41: Requesters are forbidden (HTTP 403) from reassigning or escalating tickets")
    void shouldDenyRequesterFromReassignment() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(requester);

        ReassignTicketRequest reassignReq = new ReassignTicketRequest(
                1L,
                resolver.getUsername(),
                "Core Infrastructure",
                "Unauthorized attempt"
        );

        mockMvc.perform(post("/api/v1/assignments/" + ticket.getId() + "/reassign")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reassignReq)))
                .andExpect(status().isForbidden());
    }
}
