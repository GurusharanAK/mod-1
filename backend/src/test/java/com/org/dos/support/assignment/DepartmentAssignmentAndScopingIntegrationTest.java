package com.org.dos.support.assignment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.audit.model.AuditLog;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.assignment.dto.AssignmentCallbackRequest;
import com.org.dos.support.integration.assignment.dto.ReassignTicketRequest;
import com.org.dos.support.integration.assignment.service.AssignmentService;
import com.org.dos.support.integration.model.TicketAssignmentHistory;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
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

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies mock auto-assignment (least-loaded department resolver selection), reassignment team/assignee
 * synchronization, department code alias resolution, ROLE_RESOLVER department scoping, and TicketResponse
 * assigned department metadata.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:deptassignscopingdb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.triage.worker.db-sweep-ms=3600000",
        "dos.assignment.worker.db-sweep-ms=3600000",
        "dos.integrations.assignment.mock-enabled=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class DepartmentAssignmentAndScopingIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private UserRepository userRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private TicketAssignmentHistoryRepository assignmentHistoryRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private AssignmentService assignmentService;

    private Department hrOpsDept;
    private Department engCoreDept;
    private Department itSupportDept;
    private User requester;
    private User agent;
    private User admin;
    private User hrResolver1;
    private User hrResolver2;
    private User hrAliasResolver;
    private User engAliasResolver;
    private User itResolver;

    @BeforeEach
    void setUp() {
        hrOpsDept = departmentRepository.findByCodeIgnoreCase("HR_OPS").orElseGet(() ->
                departmentRepository.save(new Department("HR_OPS", "HR Operations", "HR and company policy")));
        engCoreDept = departmentRepository.findByCodeIgnoreCase("ENG_CORE").orElseGet(() ->
                departmentRepository.save(new Department("ENG_CORE", "Engineering / Platform Core", "Core platform")));
        itSupportDept = departmentRepository.findByCodeIgnoreCase("IT_SUPPORT").orElseGet(() ->
                departmentRepository.save(new Department("IT_SUPPORT", "IT Support", "Desktop & hardware")));

        requester = userRepository.save(new User("das_req", "hash", "EMP-DAS-1", "Req User",
                "das_req@dos.local", "Sales", "HQ", "Lead", "101", Set.of(Role.ROLE_REQUESTER)));
        agent = userRepository.save(new User("das_agent", "hash", "EMP-DAS-2", "Support Agent",
                "das_agent@dos.local", "IT Support", "HQ", "Mgr", "102", Set.of(Role.ROLE_SUPPORT_AGENT)));
        admin = userRepository.save(new User("das_admin", "hash", "EMP-DAS-3", "Sys Admin",
                "das_admin@dos.local", "IT Operations", "HQ", "CTO", "103", Set.of(Role.ROLE_ADMINISTRATOR)));

        hrResolver1 = userRepository.save(new User("hr_ops001", "hash", "HR_OPS001", "HR_OPS001",
                "hr_ops001@dos.local", "HR_OPS", "HQ", "Lead", "201", Set.of(Role.ROLE_RESOLVER)));
        hrResolver2 = userRepository.save(new User("hr_ops002", "hash", "HR_OPS002", "HR_OPS002",
                "hr_ops002@dos.local", "HR_OPS", "HQ", "Lead", "202", Set.of(Role.ROLE_RESOLVER)));
        hrAliasResolver = userRepository.save(new User("hr_facilities001", "hash", "HR_FAC001", "HR_FAC001",
                "hr_facilities001@dos.local", "HR_FACILITIES", "HQ", "Lead", "203", Set.of(Role.ROLE_RESOLVER)));
        engAliasResolver = userRepository.save(new User("platform_eng001", "hash", "PLAT001", "PLAT001",
                "platform_eng001@dos.local", "PLATFORM_ENGINEERING", "HQ", "Lead", "204", Set.of(Role.ROLE_RESOLVER)));
        itResolver = userRepository.save(new User("it_support_test001", "hash", "ITS_T001", "ITS_T001",
                "it_support_test001@dos.local", "IT_SUPPORT", "HQ", "Lead", "205", Set.of(Role.ROLE_RESOLVER)));
    }

    private Ticket createTicket(String number, TicketStatus status, Department dept) {
        Ticket ticket = new Ticket(
                number,
                "Test ticket " + number,
                "Detailed description for " + number,
                TicketType.REQUEST,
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
        ticket.setPriority(TicketPriority.P3);
        if (dept != null) {
            ticket.setDepartmentId(dept.getId());
            ticket.setAssignedTeam(dept.getName());
        }
        return ticketRepository.saveAndFlush(ticket);
    }

    @Test
    @DisplayName("Mock dispatch transitions ASSIGNMENT_PENDING -> ASSIGNED and picks least-loaded department resolver")
    void mockDispatchAutoAssignsLeastLoadedDepartmentResolver() {
        // Give hr_facilities001 and hr_ops001 existing active loads so hr_ops002 is strictly least loaded
        Ticket busy1 = createTicket("DOS-20261216-8001", TicketStatus.IN_PROGRESS, hrOpsDept);
        busy1.setAssignedUser(hrResolver1);
        busy1.setAssignedUserName(hrResolver1.getFullName());
        ticketRepository.saveAndFlush(busy1);

        Ticket busy2 = createTicket("DOS-20261216-8002", TicketStatus.ASSIGNED, hrOpsDept);
        busy2.setAssignedUser(hrAliasResolver);
        busy2.setAssignedUserName(hrAliasResolver.getFullName());
        ticketRepository.saveAndFlush(busy2);

        Ticket pending = createTicket("DOS-20261216-8003", TicketStatus.ASSIGNMENT_PENDING, hrOpsDept);
        pending.setAssignedTeam(null);
        pending = ticketRepository.saveAndFlush(pending);

        var result = assignmentService.dispatchTicket(pending.getId(), admin);
        assertTrue(result.success());

        Ticket assigned = ticketRepository.findById(pending.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNED, assigned.getStatus());
        assertEquals(hrOpsDept.getId(), assigned.getDepartmentId());
        assertEquals("HR Operations", assigned.getAssignedTeam());
        assertNotNull(assigned.getAssignedUser());
        assertEquals(hrResolver2.getId(), assigned.getAssignedUser().getId());
        assertEquals(hrResolver2.getFullName(), assigned.getAssignedUserName());
        assertNotNull(assigned.getAssignedAt());

        List<TicketAssignmentHistory> history = assignmentHistoryRepository.findByTicketIdOrderByAssignedAtDesc(pending.getId());
        assertFalse(history.isEmpty());
        assertEquals("HR Operations", history.get(0).getAssignedTeam());
        assertEquals(hrResolver2.getId(), history.get(0).getAssignedUser().getId());

        List<AuditLog> audits = auditLogRepository.findByEntityTypeAndEntityId(
                "TICKET", pending.getTicketNumber(), PageRequest.of(0, 10)).getContent();
        assertTrue(audits.stream().anyMatch(a -> "ASSIGNMENT_CALLBACK_APPLIED".equals(a.getAction())));
    }

    @Test
    @DisplayName("Reassigning to another department syncs assignedTeam, clears stale assignee, and moves to ASSIGNED")
    void reassignTicketSyncsDepartmentTeamClearsStaleAssigneeAndTransitionsToAssigned() {
        Ticket ticket = createTicket("DOS-20261216-8010", TicketStatus.IN_PROGRESS, itSupportDept);
        ticket.setAssignedUser(itResolver);
        ticket.setAssignedUserName(itResolver.getFullName());
        ticket = ticketRepository.saveAndFlush(ticket);

        ReassignTicketRequest request = new ReassignTicketRequest(
                hrOpsDept.getId(),
                null,
                null,
                "Policy verification belongs to HR Operations"
        );
        assignmentService.reassignTicket(ticket.getId(), request, agent);

        Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNED, updated.getStatus());
        assertEquals(hrOpsDept.getId(), updated.getDepartmentId());
        assertEquals("HR Operations", updated.getAssignedTeam());
        assertNull(updated.getAssignedUser());
        assertNull(updated.getAssignedUserName());
    }

    @Test
    @DisplayName("Assignment callback resolves department alias and syncs departmentId")
    void assignmentCallbackResolvesDepartmentAliasAndSyncsDepartmentId() {
        Ticket ticket = createTicket("DOS-20261216-8020", TicketStatus.ASSIGNMENT_PENDING, null);

        boolean processed = assignmentService.handleAssignmentCallback(
                new AssignmentCallbackRequest(
                        ticket.getTicketNumber(),
                        "HR_FACILITIES",
                        hrAliasResolver.getUsername(),
                        "Routed via alias",
                        Instant.now()
                ),
                "WH-ALIAS-8020"
        );

        assertTrue(processed);
        Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNED, updated.getStatus());
        assertEquals(hrOpsDept.getId(), updated.getDepartmentId());
        assertEquals("HR_FACILITIES", updated.getAssignedTeam());
        assertEquals(hrAliasResolver.getId(), updated.getAssignedUser().getId());
    }

    @Test
    @DisplayName("ROLE_RESOLVER list query is department-scoped (with alias support) and exposes TicketResponse department fields")
    void resolverSearchIsDepartmentScopedAndReturnsDepartmentFieldsInTicketResponse() throws Exception {
        Ticket hrUnassigned = createTicket("DOS-20261216-8031", TicketStatus.ASSIGNMENT_PENDING, hrOpsDept);
        Ticket hrAssignedToPeer = createTicket("DOS-20261216-8032", TicketStatus.ASSIGNED, hrOpsDept);
        hrAssignedToPeer.setAssignedUser(hrResolver1);
        hrAssignedToPeer.setAssignedUserName(hrResolver1.getFullName());
        ticketRepository.saveAndFlush(hrAssignedToPeer);

        Ticket itOtherDept = createTicket("DOS-20261216-8033", TicketStatus.ASSIGNED, itSupportDept);
        itOtherDept.setAssignedUser(itResolver);
        itOtherDept.setAssignedUserName(itResolver.getFullName());
        ticketRepository.saveAndFlush(itOtherDept);

        // Cross-department ticket explicitly assigned to hrAliasResolver should still be visible to them
        Ticket engDirectlyAssignedToHrAlias = createTicket("DOS-20261216-8034", TicketStatus.ASSIGNED, engCoreDept);
        engDirectlyAssignedToHrAlias.setAssignedUser(hrAliasResolver);
        engDirectlyAssignedToHrAlias.setAssignedUserName(hrAliasResolver.getFullName());
        ticketRepository.saveAndFlush(engDirectlyAssignedToHrAlias);

        String hrAliasToken = "Bearer " + jwtTokenProvider.generateAccessToken(hrAliasResolver);
        String agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(agent);
        String adminToken = "Bearer " + jwtTokenProvider.generateAccessToken(admin);

        // HR_FACILITIES alias resolver sees HR_OPS unassigned + peer tickets + directly assigned ticket, NOT IT_SUPPORT
        mockMvc.perform(get("/api/v1/tickets")
                        .header("Authorization", hrAliasToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(3)))
                .andExpect(jsonPath("$.content[*].ticketNumber", hasItem(hrUnassigned.getTicketNumber())))
                .andExpect(jsonPath("$.content[*].ticketNumber", hasItem(hrAssignedToPeer.getTicketNumber())))
                .andExpect(jsonPath("$.content[*].ticketNumber", hasItem(engDirectlyAssignedToHrAlias.getTicketNumber())))
                .andExpect(jsonPath("$.content[*].ticketNumber", not(hasItem(itOtherDept.getTicketNumber()))));

        // Single-ticket GET exposes departmentId, departmentCode, departmentName
        mockMvc.perform(get("/api/v1/tickets/{id}", hrUnassigned.getId())
                        .header("Authorization", hrAliasToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.departmentId", is(hrOpsDept.getId().intValue())))
                .andExpect(jsonPath("$.departmentCode", is("HR_OPS")))
                .andExpect(jsonPath("$.departmentName", is("HR Operations")))
                .andExpect(jsonPath("$.assignedTeam", is("HR Operations")));

        // Support Agent and Administrator remain unscoped and see all 4 tickets
        mockMvc.perform(get("/api/v1/tickets")
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(4)));

        mockMvc.perform(get("/api/v1/tickets")
                        .header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(4)));

        // Alias resolver (PLATFORM_ENGINEERING -> ENG_CORE) can accept ticket routed to ENG_CORE
        Ticket engPending = createTicket("DOS-20261216-8035", TicketStatus.ASSIGNMENT_PENDING, engCoreDept);
        String engAliasToken = "Bearer " + jwtTokenProvider.generateAccessToken(engAliasResolver);
        mockMvc.perform(post("/api/v1/tickets/{ticketId}/accept", engPending.getId())
                        .header("Authorization", engAliasToken)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("IN_PROGRESS")))
                .andExpect(jsonPath("$.departmentId", is(engCoreDept.getId().intValue())))
                .andExpect(jsonPath("$.departmentCode", is("ENG_CORE")))
                .andExpect(jsonPath("$.departmentName", is("Engineering / Platform Core")))
                .andExpect(jsonPath("$.assignedUserId", is(engAliasResolver.getId().intValue())));
    }

    @Test
    @DisplayName("Reassign resolves target user by username (case-insensitive), email, employeeId, and fullName, and GET /assignments/assignees lists assignable users")
    void reassignResolvesMultipleUserIdentifiersAndAssigneesEndpointListsUsers() throws Exception {
        Ticket ticket = createTicket("DOS-20261216-8040", TicketStatus.ASSIGNMENT_PENDING, hrOpsDept);

        // 1. Case-insensitive username
        assignmentService.reassignTicket(ticket.getId(),
                new ReassignTicketRequest(hrOpsDept.getId(), hrResolver1.getUsername().toUpperCase(), null, "By username"),
                agent);
        assertEquals(hrResolver1.getId(), ticketRepository.findById(ticket.getId()).orElseThrow().getAssignedUser().getId());

        // 2. Email
        assignmentService.reassignTicket(ticket.getId(),
                new ReassignTicketRequest(hrOpsDept.getId(), hrResolver2.getEmail().toUpperCase(), null, "By email"),
                agent);
        assertEquals(hrResolver2.getId(), ticketRepository.findById(ticket.getId()).orElseThrow().getAssignedUser().getId());

        // 3. Employee ID
        assignmentService.reassignTicket(ticket.getId(),
                new ReassignTicketRequest(itSupportDept.getId(), itResolver.getEmployeeId().toLowerCase(), null, "By empId"),
                agent);
        assertEquals(itResolver.getId(), ticketRepository.findById(ticket.getId()).orElseThrow().getAssignedUser().getId());

        // 4. Full name
        assignmentService.reassignTicket(ticket.getId(),
                new ReassignTicketRequest(hrOpsDept.getId(), hrResolver1.getFullName().toUpperCase(), null, "By fullName"),
                agent);
        assertEquals(hrResolver1.getId(), ticketRepository.findById(ticket.getId()).orElseThrow().getAssignedUser().getId());

        // 5. Unknown identifier throws USER_NOT_FOUND
        BusinessException ex = assertThrows(BusinessException.class, () ->
                assignmentService.reassignTicket(ticket.getId(),
                        new ReassignTicketRequest(hrOpsDept.getId(), "nonexistent-user-xyz", null, "Invalid user"),
                        agent));
        assertEquals(ErrorCode.USER_NOT_FOUND, ex.getErrorCode());

        // 6. GET /api/v1/assignments/assignees lists assignable users and supports department filtering
        String agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(agent);
        mockMvc.perform(get("/api/v1/assignments/assignees")
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].username", hasItem(hrResolver1.getUsername())))
                .andExpect(jsonPath("$[*].username", hasItem(itResolver.getUsername())));

        mockMvc.perform(get("/api/v1/assignments/assignees")
                        .param("departmentId", String.valueOf(itSupportDept.getId()))
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].username", hasItem(itResolver.getUsername())))
                .andExpect(jsonPath("$[*].username", not(hasItem(hrResolver1.getUsername()))));
    }
}
