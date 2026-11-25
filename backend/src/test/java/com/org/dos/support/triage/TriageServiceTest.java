package com.org.dos.support.triage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.service.TicketService;
import com.org.dos.support.triage.client.LocalFallbackTriageClient;
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.dto.TriageDetailsResponse;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.model.TicketAiTriage;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.repository.TicketAiOverrideRepository;
import com.org.dos.support.triage.repository.TicketAiTriageRepository;
import com.org.dos.support.triage.service.TriageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests for AI Triage service, autonomous threshold logic,
 * and support agent manual triage workflow.
 * Traceability: FR-05, FR-06, FR-07, FR-08, FR-09, FR-10, FR-29, FR-31, OQ-10
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TriageServiceTest {

    @Autowired
    private TriageService triageService;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private DepartmentRepository departmentRepository;

    @Autowired
    private TicketAiTriageRepository triageRepository;

    @Autowired
    private TicketAiOverrideRepository overrideRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TicketService ticketService;

    private User requester;
    private User agent;
    private Department itDept;
    private Department infosecDept;

    @BeforeEach
    void setUp() {
        requester = userRepository.findByUsername("requester").orElseGet(() ->
                userRepository.save(new User("requester", "hash", "EMP-100", "Alice", "alice@dos.local",
                        "Eng", "HQ", "Lead", "123", Set.of(Role.ROLE_REQUESTER))));

        agent = userRepository.findByUsername("agent").orElseGet(() ->
                userRepository.save(new User("agent", "hash", "EMP-200", "Bob", "agent@dos.local",
                        "Support", "HQ", "Mgr", "456", Set.of(Role.ROLE_SUPPORT_AGENT))));

        itDept = departmentRepository.findByCodeIgnoreCase("IT_SUPPORT").orElseGet(() ->
                departmentRepository.save(new Department("IT_SUPPORT", "IT Support", "Hardware & desktop")));

        infosecDept = departmentRepository.findByCodeIgnoreCase("INFOSEC").orElseGet(() ->
                departmentRepository.save(new Department("INFOSEC", "Information Security", "Security & VPN")));
    }

    @Test
    @DisplayName("FR-29: Autonomous application when AI confidence >= 0.75 threshold (moves to TRIAGED)")
    void shouldAutoApplyClassificationWhenConfidenceAboveThreshold() {
        Ticket ticket = new Ticket(
                "DOS-20261021-0001",
                "VPN gateway certificate expired",
                "TLS handshake fails when connecting to GlobalProtect VPN with SSL certificate alert.",
                TicketType.BUG,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName()
        );
        ticket = ticketRepository.save(ticket);

        TicketAiTriage triage = triageService.processTicketTriage(ticket.getId());

        assertNotNull(triage);
        assertTrue(triage.isAutoApplied());
        assertTrue(triage.getConfidenceScore().compareTo(new BigDecimal("0.75")) >= 0);

        Ticket updatedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNMENT_PENDING, updatedTicket.getStatus());
        assertNotNull(updatedTicket.getDepartmentId());
        assertNotNull(updatedTicket.getPriority());
    }

    @Test
    @DisplayName("FR-31: Ambiguous ticket routes to MANUAL_TRIAGE when confidence < 0.75 threshold")
    void shouldRouteToManualTriageWhenConfidenceBelowThreshold() {
        Ticket sparseTicket = new Ticket(
                "DOS-20261021-0002",
                "broken",
                "need help please",
                TicketType.BUG,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName()
        );
        sparseTicket = ticketRepository.save(sparseTicket);

        TicketAiTriage triage = triageService.processTicketTriage(sparseTicket.getId());

        assertNotNull(triage);
        assertFalse(triage.isAutoApplied());
        assertTrue(triage.getConfidenceScore().compareTo(new BigDecimal("0.75")) < 0);

        Ticket updatedTicket = ticketRepository.findById(sparseTicket.getId()).orElseThrow();
        assertEquals(TicketStatus.MANUAL_TRIAGE, updatedTicket.getStatus());

        // Verify ticket appears in manual review queue (FR-31)
        final String sparseNum = sparseTicket.getTicketNumber();
        Page<TicketResponse> manualQueue = triageService.getManualTriageQueue(PageRequest.of(0, 10));
        assertTrue(manualQueue.getContent().stream()
                .anyMatch(t -> t.ticketNumber().equals(sparseNum)));
    }

    @Test
    @DisplayName("FR-10: Support agent overrides AI triage with mandatory reason (moves to TRIAGED)")
    void shouldAllowSupportAgentToOverrideTriageWithReason() {
        Ticket ticket = new Ticket(
                "DOS-20261021-0003",
                "need help",
                "please fix my laptop display",
                TicketType.BUG,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName()
        );
        ticket = ticketRepository.save(ticket);
        triageService.processTicketTriage(ticket.getId());

        ManualTriageOverrideRequest overrideRequest = new ManualTriageOverrideRequest(
                itDept.getId(),
                TicketPriority.P2,
                "Workstation Hardware",
                "Display Monitor",
                "Display issue is blocking employee from presenting in quarterly executive review.",
                TicketType.INCIDENT
        );

        TicketResponse response = triageService.overrideTriage(ticket.getId(), overrideRequest, agent);

        assertEquals(TicketStatus.ASSIGNMENT_PENDING, response.status());
        assertEquals(TicketPriority.P2, response.priority());
        assertEquals(TicketType.INCIDENT, response.submissionType());

        TriageDetailsResponse details = triageService.getTriageDetails(ticket.getId());
        assertTrue(details.overrides().size() >= 1);
        assertTrue(details.overrides().stream().anyMatch(o -> "SUBMISSION_TYPE".equals(o.fieldName())
                && "INCIDENT".equals(o.newValue())));
        assertEquals("Bob", details.overrides().get(0).overriddenByName());
        assertEquals("Display issue is blocking employee from presenting in quarterly executive review.",
                details.overrides().get(0).overrideReason());
    }

    @Test
    @DisplayName("FR-10/FR-31: Support agent confirms low-confidence AI recommendation (moves to TRIAGED)")
    void shouldAllowSupportAgentToConfirmTriage() {
        Ticket ticket = new Ticket(
                "DOS-20261021-0004",
                "sparse ticket",
                "printer not responding",
                TicketType.BUG,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName()
        );
        ticket = ticketRepository.save(ticket);
        triageService.processTicketTriage(ticket.getId());

        TicketResponse confirmed = triageService.confirmAiTriage(ticket.getId(), agent);

        assertEquals(TicketStatus.ASSIGNMENT_PENDING, confirmed.status());
    }
}
