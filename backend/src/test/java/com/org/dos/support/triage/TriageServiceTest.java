package com.org.dos.support.triage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.admin.model.RoutingRule;
import com.org.dos.support.admin.repository.RoutingRuleRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.service.TicketService;
import com.org.dos.support.triage.client.LocalFallbackTriageClient;
import com.org.dos.support.triage.client.TriageClient;
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.dto.TriageClassificationResult;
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
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

    @Autowired
    private RoutingRuleRepository routingRuleRepository;

    @Autowired
    private SlaCalculationService slaCalculationService;

    @Autowired
    private ObjectMapper objectMapper;

    private User requester;
    private User agent;
    private Department itDept;
    private Department infosecDept;
    private Department hrDept;
    private Department engDept;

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

        hrDept = departmentRepository.findByCodeIgnoreCase("HR_OPS").orElseGet(() ->
                departmentRepository.save(new Department("HR_OPS", "HR Operations", "Employee onboarding, HR systems and policies")));

        engDept = departmentRepository.findByCodeIgnoreCase("ENG_CORE").orElseGet(() ->
                departmentRepository.save(new Department("ENG_CORE", "Engineering / Platform Core", "Core APIs and microservices")));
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

    @Test
    @DisplayName("Fallback routes 'policy verification issue' to HR_OPS and short 'hr issue' to MANUAL_TRIAGE with HR_OPS recommended")
    void shouldClassifyHrAndPolicyTicketsAccuratelyInFallback() {
        // 1. Short "hr issue" (< 25 chars) -> matches HR keyword -> HR_OPS at low confidence (0.60) -> MANUAL_TRIAGE
        Ticket shortHr = ticketRepository.save(new Ticket(
                "DOS-20261216-0001", "hr issue", "hr issue", TicketType.REQUEST,
                requester, requester.getEmployeeId(), requester.getFullName(), requester.getEmail(),
                requester.getDepartment(), requester.getLocation(), requester.getManagerName()));

        TicketAiTriage shortTriage = triageService.processTicketTriage(shortHr.getId());
        assertNotNull(shortTriage);
        assertEquals("HR_OPS", shortTriage.getRecommendedDepartment().getCode());
        assertFalse(shortTriage.isAutoApplied());
        assertEquals(0, shortTriage.getConfidenceScore().compareTo(new BigDecimal("0.6000")));
        assertEquals(TicketStatus.MANUAL_TRIAGE, ticketRepository.findById(shortHr.getId()).orElseThrow().getStatus());

        // 2. "policy verification issue" / "Company policy verification issue" -> HR_OPS with high confidence -> ASSIGNMENT_PENDING
        Ticket policyTicket = ticketRepository.save(new Ticket(
                "DOS-20261216-0002", "policy verification issue", "Company policy verification issue", TicketType.REQUEST,
                requester, requester.getEmployeeId(), requester.getFullName(), requester.getEmail(),
                requester.getDepartment(), requester.getLocation(), requester.getManagerName()));

        TicketAiTriage policyTriage = triageService.processTicketTriage(policyTicket.getId());
        assertNotNull(policyTriage);
        assertEquals("HR_OPS", policyTriage.getRecommendedDepartment().getCode());
        assertTrue(policyTriage.isAutoApplied());
        Ticket updatedPolicy = ticketRepository.findById(policyTicket.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNMENT_PENDING, updatedPolicy.getStatus());
        assertEquals(hrDept.getId(), updatedPolicy.getDepartmentId());
        assertEquals(hrDept.getName(), updatedPolicy.getAssignedTeam());

        // 3. Unmatched generic long ticket -> low confidence (0.58 < 0.75) -> MANUAL_TRIAGE without bogus symptoms
        Ticket genericTicket = ticketRepository.save(new Ticket(
                "DOS-20261216-0003", "general inquiry regarding quarterly planning",
                "Could someone clarify the general timeline for upcoming team events?", TicketType.OTHER,
                requester, requester.getEmployeeId(), requester.getFullName(), requester.getEmail(),
                requester.getDepartment(), requester.getLocation(), requester.getManagerName()));

        TicketAiTriage genericTriage = triageService.processTicketTriage(genericTicket.getId());
        assertNotNull(genericTriage);
        assertFalse(genericTriage.isAutoApplied());
        assertEquals(0, genericTriage.getConfidenceScore().compareTo(new BigDecimal("0.5800")));
        assertFalse(genericTriage.getExtractedSymptoms().contains("Application crash upon search"));
        assertEquals(TicketStatus.MANUAL_TRIAGE, ticketRepository.findById(genericTicket.getId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("LocalFallbackTriageClient resolves legacy aliases (HR_FACILITIES, PLATFORM_ENGINEERING) and avoids substring false positives")
    void shouldResolveDepartmentAliasesAndAvoidWordSubstringFalsePositives() {
        LocalFallbackTriageClient fallback = new LocalFallbackTriageClient();
        Department legacyHr = new Department("HR_FACILITIES", "HR & Facilities", "Employee workplace");
        Department legacyEng = new Department("PLATFORM_ENGINEERING", "Engineering / Platform Core", "APIs");
        Department itSupport = new Department("IT_SUPPORT", "IT Support", "Desktop");

        Ticket policyTicket = new Ticket();
        policyTicket.setTitle("Company policy verification");
        policyTicket.setDescription("Need assistance verifying employee leave policy details.");
        TriageClassificationResult hrResult = fallback.classify(policyTicket, List.of(itSupport, legacyHr, legacyEng));
        assertEquals("HR_FACILITIES", hrResult.recommendedDepartmentCode());

        // "three" / "chrome" must NOT trigger "hr" keyword
        Ticket bugTicket = new Ticket();
        bugTicket.setTitle("Chrome browser throws exception on three pages");
        bugTicket.setDescription("Backend API endpoint returns NullPointerException on checkout.");
        TriageClassificationResult engResult = fallback.classify(bugTicket, List.of(itSupport, legacyHr, legacyEng));
        assertEquals("PLATFORM_ENGINEERING", engResult.recommendedDepartmentCode());
    }

    @Test
    @DisplayName("TriageService routes unmatched or inactive department codes to MANUAL_TRIAGE instead of falling back to IT_SUPPORT")
    void shouldRouteUnmatchedDepartmentCodeToManualTriage() {
        TriageClient stubClient = mock(TriageClient.class);
        when(stubClient.getModelVersion()).thenReturn("stub-model");
        when(stubClient.classify(any(), any())).thenReturn(new TriageClassificationResult(
                TicketType.BUG, "Unknown", "Unknown", "NON_EXISTENT_DEPT",
                TicketPriority.P3, new BigDecimal("0.9500"), "Test",
                List.of(), List.of(), List.of(), "{}"));

        TriageService isolatedService = new TriageService(
                ticketRepository, departmentRepository, triageRepository, overrideRepository,
                stubClient, ticketService, objectMapper, slaCalculationService);

        Ticket ticket = ticketRepository.save(new Ticket(
                "DOS-20261216-0004", "Unknown routing target test",
                "Detailed description that triggers stub model returning unknown department.", TicketType.BUG,
                requester, requester.getEmployeeId(), requester.getFullName(), requester.getEmail(),
                requester.getDepartment(), requester.getLocation(), requester.getManagerName()));

        TicketAiTriage triage = isolatedService.processTicketTriage(ticket.getId());
        assertNull(triage);
        Ticket reloaded = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.MANUAL_TRIAGE, reloaded.getStatus());
        assertNull(reloaded.getDepartmentId());
    }

    @Test
    @DisplayName("TriageService deterministically applies active RoutingRules in priorityOrder")
    void shouldApplyDeterministicRoutingRulesByPriorityOrder() {
        routingRuleRepository.save(new RoutingRule(
                "Low Priority General Rule", "Billing", "invoice", itDept, 10, true));
        routingRuleRepository.save(new RoutingRule(
                "High Priority Security Invoice Rule", "Compliance", "invoice", infosecDept, 1, true));

        Ticket ticket = ticketRepository.save(new Ticket(
                "DOS-20261216-0005", "Suspicious vendor invoice review",
                "Please verify whether this unexpected external invoice is legitimate.", TicketType.REQUEST,
                requester, requester.getEmployeeId(), requester.getFullName(), requester.getEmail(),
                requester.getDepartment(), requester.getLocation(), requester.getManagerName()));

        TicketAiTriage triage = triageService.processTicketTriage(ticket.getId());
        assertNotNull(triage);
        assertTrue(triage.isAutoApplied());
        assertEquals("INFOSEC", triage.getRecommendedDepartment().getCode());
        assertTrue(triage.getRationale().contains("High Priority Security Invoice Rule"));

        Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNMENT_PENDING, updated.getStatus());
        assertEquals(infosecDept.getId(), updated.getDepartmentId());
        assertEquals(infosecDept.getName(), updated.getAssignedTeam());
    }
}
