package com.org.dos.support.assignment;

import com.org.dos.support.audit.model.AuditLog;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.integration.assignment.dto.AcceptTicketRequest;
import com.org.dos.support.integration.model.TicketAssignmentHistory;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketStatusHistory;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for explicit ticket ownership acceptance (`POST /api/v1/tickets/{ticketId}/accept`).
 * Traceability: FR-12, FR-13, FR-18, FR-26, FR-41, NFR-14
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AcceptTicketOwnershipIntegrationTest {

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
    private TicketAssignmentHistoryRepository assignmentHistoryRepository;

    @Autowired
    private TicketStatusHistoryRepository statusHistoryRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    private Department engDept;
    private Department secDept;
    private User requester;
    private User agent;
    private User engResolver;
    private User engPeerResolver;
    private User secResolver;
    private User admin;

    @BeforeEach
    void setUp() {
        engDept = departmentRepository.findByCodeIgnoreCase("ENG").orElseGet(() ->
                departmentRepository.save(new Department("ENG", "Engineering", "Engineering Support")));
        secDept = departmentRepository.findByCodeIgnoreCase("SEC").orElseGet(() ->
                departmentRepository.save(new Department("SEC", "Security", "Security Ops")));

        requester = userRepository.save(new User("accept-req", "hash", "EMP-A1", "Req User",
                "accept-req@dos.local", "Sales", "HQ", "Lead", "111", Set.of(Role.ROLE_REQUESTER)));

        agent = userRepository.save(new User("accept-agent", "hash", "EMP-A2", "Agent User",
                "accept-agent@dos.local", "Support", "HQ", "Mgr", "222", Set.of(Role.ROLE_SUPPORT_AGENT)));

        engResolver = userRepository.save(new User("accept-eng-1", "hash", "EMP-A3", "Eng Resolver One",
                "eng1@dos.local", "Engineering", "HQ", "Lead", "333", Set.of(Role.ROLE_RESOLVER)));

        engPeerResolver = userRepository.save(new User("accept-eng-2", "hash", "EMP-A4", "Eng Resolver Two",
                "eng2@dos.local", "Engineering", "HQ", "Lead", "444", Set.of(Role.ROLE_RESOLVER)));

        secResolver = userRepository.save(new User("accept-sec-1", "hash", "EMP-A5", "Sec Resolver",
                "sec1@dos.local", "Security", "HQ", "Lead", "555", Set.of(Role.ROLE_RESOLVER)));

        admin = userRepository.save(new User("accept-admin", "hash", "EMP-A9", "Global Admin",
                "accept-admin@dos.local", "IT", "HQ", "CTO", "999", Set.of(Role.ROLE_ADMINISTRATOR)));
    }

    private Ticket createQueueTicket(String number, TicketStatus status, Department dept) {
        Ticket ticket = new Ticket(
                number,
                "Acceptance workflow verification ticket " + number,
                "Detailed reproduction steps for ownership test",
                TicketType.BUG,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName(),
                requester.getContactPhone()
        );
        ticket.setStatus(status);
        ticket.setPriority(TicketPriority.P2);
        ticket.setCategory("Backend");
        ticket.setDepartmentId(dept.getId());
        ticket.setAssignedTeam(dept.getName());
        ticket.setResponseDeadline(Instant.now().plusSeconds(3600));
        ticket.setResolutionDeadline(Instant.now().plusSeconds(14400));
        return ticketRepository.saveAndFlush(ticket);
    }

    @Test
    @DisplayName("Resolver accepts department-queued ASSIGNED ticket and records ownership, SLA, history & audit")
    void resolverAcceptsAssignedDepartmentTicket() throws Exception {
        Ticket ticket = createQueueTicket("DOS-20261125-9101", TicketStatus.ASSIGNED, engDept);
        String token = jwtTokenProvider.generateAccessToken(engResolver);

        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", ticket.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("If-Match", "\"" + ticket.getVersion() + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AcceptTicketRequest(ticket.getVersion(), "Taking ownership"))))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", containsString("\"")))
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignedUserId").value(engResolver.getId()))
                .andExpect(jsonPath("$.assignedUserName").value(engResolver.getFullName()))
                .andExpect(jsonPath("$.firstRespondedAt", notNullValue()));

        Ticket saved = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.IN_PROGRESS, saved.getStatus());
        assertEquals(engResolver.getId(), saved.getAssignedUser().getId());
        assertNotNull(saved.getFirstRespondedAt());

        List<TicketAssignmentHistory> assignHistory = assignmentHistoryRepository.findByTicketIdOrderByAssignedAtDesc(ticket.getId());
        assertFalse(assignHistory.isEmpty());
        assertTrue(assignHistory.get(0).getReassignmentReason().startsWith("SELF_ACCEPT:"));

        List<TicketStatusHistory> statusHistory = statusHistoryRepository.findByTicketIdOrderByCreatedAtAsc(ticket.getId());
        assertTrue(statusHistory.stream().anyMatch(h -> h.getToStatus() == TicketStatus.IN_PROGRESS));

        List<AuditLog> audits = auditLogRepository.findByEntityTypeAndEntityId(
                "TICKET", String.valueOf(ticket.getId()), PageRequest.of(0, 10)).getContent();
        assertTrue(audits.stream().anyMatch(a -> "TICKET_ACCEPTED".equals(a.getAction())));
    }

    @Test
    @DisplayName("Resolver from another department receives 403 Forbidden")
    void resolverFromOtherDepartmentRejected() throws Exception {
        Ticket ticket = createQueueTicket("DOS-20261125-9102", TicketStatus.ASSIGNED, engDept);
        String secToken = jwtTokenProvider.generateAccessToken(secResolver);

        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", ticket.getId())
                        .header("Authorization", "Bearer " + secToken)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Administrator can accept any eligible ticket across departments")
    void adminCanAcceptCrossDepartmentTicket() throws Exception {
        Ticket ticket = createQueueTicket("DOS-20261125-9103", TicketStatus.ASSIGNMENT_PENDING, engDept);
        String adminToken = jwtTokenProvider.generateAccessToken(admin);

        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", ticket.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.assignedUserId").value(admin.getId()))
                .andExpect(jsonPath("$.assignedUserName").value(admin.getFullName()));
    }

    @Test
    @DisplayName("Requester and Support Agent cannot accept tickets (403 Forbidden)")
    void requesterAndAgentCannotAcceptTicket() throws Exception {
        Ticket ticket = createQueueTicket("DOS-20261125-9104", TicketStatus.ASSIGNED, engDept);

        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", ticket.getId())
                        .header("Authorization", "Bearer " + jwtTokenProvider.generateAccessToken(requester))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", ticket.getId())
                        .header("Authorization", "Bearer " + jwtTokenProvider.generateAccessToken(agent))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Stale If-Match or concurrent second resolver accept returns 409 Conflict")
    void staleVersionOrSecondResolverReturnsConflict() throws Exception {
        Ticket ticket = createQueueTicket("DOS-20261125-9105", TicketStatus.ASSIGNED, engDept);
        Integer initialVersion = ticket.getVersion();

        // Stale If-Match rejected with 409
        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", ticket.getId())
                        .header("Authorization", "Bearer " + jwtTokenProvider.generateAccessToken(engResolver))
                        .header("If-Match", "\"" + (initialVersion + 99) + "\"")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict());

        // First resolver accepts successfully
        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", ticket.getId())
                        .header("Authorization", "Bearer " + jwtTokenProvider.generateAccessToken(engResolver))
                        .header("If-Match", "\"" + initialVersion + "\"")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));

        // Second resolver attempting to accept already-owned IN_PROGRESS ticket fails with 409 Conflict
        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", ticket.getId())
                        .header("Authorization", "Bearer " + jwtTokenProvider.generateAccessToken(engPeerResolver))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict());
    }
}
