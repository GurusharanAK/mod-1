package com.org.dos.support.triage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.service.TriageService;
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

import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * REST integration tests for Support Agent manual triage queue and human overrides.
 * Traceability: FR-09, FR-10, FR-31, FR-41
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class ManualTriageIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DepartmentRepository departmentRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TriageService triageService;

    private String agentToken;
    private String requesterToken;
    private Department itDept;
    private Department infraDept;
    private User requester;

    @BeforeEach
    void setUp() {
        User agent = userRepository.findByUsername("agent").orElseGet(() ->
                userRepository.save(new User("agent", "hash", "EMP-200", "Bob Agent", "agent@dos.local",
                        "IT Support", "HQ", "Mgr", "123", Set.of(Role.ROLE_SUPPORT_AGENT))));
        agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(agent);

        requester = userRepository.findByUsername("requester").orElseGet(() ->
                userRepository.save(new User("requester", "hash", "EMP-100", "Alice Req", "requester@dos.local",
                        "Engineering", "HQ", "Lead", "456", Set.of(Role.ROLE_REQUESTER))));
        requesterToken = "Bearer " + jwtTokenProvider.generateAccessToken(requester);

        itDept = departmentRepository.findByCodeIgnoreCase("IT_SUPPORT").orElseGet(() ->
                departmentRepository.save(new Department("IT_SUPPORT", "IT Support", "Desktop & Hardware")));

        infraDept = departmentRepository.findByCodeIgnoreCase("DEVOPS_INFRA").orElseGet(() ->
                departmentRepository.save(new Department("DEVOPS_INFRA", "DevOps & Cloud Infrastructure", "Cloud & Servers")));
    }

    @Test
    @DisplayName("FR-31/FR-41: Support Agent can access manual triage queue; Requester is forbidden (403)")
    void shouldEnforceRbacOnManualTriageQueue() throws Exception {
        // Create a ticket in MANUAL_TRIAGE
        Ticket ticket = new Ticket("DOS-20261021-9901", "broken", "sparse details", TicketType.BUG,
                requester, "EMP-100", "Alice", "alice@dos.local", "Engineering", "HQ", null);
        ticket = ticketRepository.save(ticket);
        triageService.processTicketTriage(ticket.getId());

        // Agent access -> 200 OK
        mockMvc.perform(get("/api/v1/triage/manual-queue")
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", not(empty())));

        // Requester access -> 403 Forbidden
        mockMvc.perform(get("/api/v1/triage/manual-queue")
                        .header("Authorization", requesterToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("FR-10: Support Agent overrides AI triage with mandatory reason (200 OK)")
    void shouldOverrideTriageSuccessfully() throws Exception {
        Ticket ticket = new Ticket("DOS-20261021-9902", "need help", "laptop dock", TicketType.BUG,
                requester, "EMP-100", "Alice", "alice@dos.local", "Engineering", "HQ", null);
        ticket = ticketRepository.save(ticket);
        triageService.processTicketTriage(ticket.getId());

        ManualTriageOverrideRequest overrideRequest = new ManualTriageOverrideRequest(
                infraDept.getId(),
                TicketPriority.P2,
                "Cloud Infrastructure",
                "Kubernetes Cluster",
                "Reassigned to Cloud team because pod evictions are impacting test environments."
        );

        mockMvc.perform(post("/api/v1/triage/{id}/override", ticket.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(overrideRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ASSIGNMENT_PENDING")))
                .andExpect(jsonPath("$.priority", is("P2")));

        // Verify audit details endpoint reflects the override (FR-09, FR-10)
        mockMvc.perform(get("/api/v1/triage/{id}", ticket.getId())
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overrides", hasSize(greaterThanOrEqualTo(1))))
                .andExpect(jsonPath("$.overrides[0].overrideReason", containsString("pod evictions")));
    }

    @Test
    @DisplayName("FR-10: Override without mandatory reason fails validation with 400 Bad Request")
    void shouldRejectOverrideWithoutReason() throws Exception {
        Ticket ticket = new Ticket("DOS-20261021-9903", "broken", "sparse details", TicketType.BUG,
                requester, "EMP-100", "Alice", "alice@dos.local", "Engineering", "HQ", null);
        ticket = ticketRepository.save(ticket);

        ManualTriageOverrideRequest invalidRequest = new ManualTriageOverrideRequest(
                itDept.getId(),
                TicketPriority.P3,
                "Hardware",
                "Monitor",
                "" // Empty reason is forbidden
        );

        mockMvc.perform(post("/api/v1/triage/{id}/override", ticket.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")));
    }

    @Test
    @DisplayName("FR-10/FR-31: Support Agent confirms low-confidence AI recommendation (200 OK)")
    void shouldConfirmAiTriageSuccessfully() throws Exception {
        Ticket ticket = new Ticket("DOS-20261021-9904", "printer issue", "paper jam on 2nd floor", TicketType.BUG,
                requester, "EMP-100", "Alice", "alice@dos.local", "Engineering", "HQ", null);
        ticket = ticketRepository.save(ticket);
        triageService.processTicketTriage(ticket.getId());

        mockMvc.perform(post("/api/v1/triage/{id}/confirm", ticket.getId())
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ASSIGNMENT_PENDING")));
    }
}
