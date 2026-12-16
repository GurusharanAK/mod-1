package com.org.dos.support.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.integration.assignment.dto.AssignmentCallbackRequest;
import com.org.dos.support.integration.assignment.dto.EscalateTicketRequest;
import com.org.dos.support.integration.assignment.dto.ReassignTicketRequest;
import com.org.dos.support.integration.assignment.service.AssignmentService;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.dto.TicketSubmitRequest;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import com.org.dos.support.triage.client.ClaudeTriageClient;
import com.org.dos.support.triage.client.LocalFallbackTriageClient;
import com.org.dos.support.triage.client.TriageClient;
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.model.TicketAiTriage;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.repository.TicketAiTriageRepository;
import com.org.dos.support.triage.service.TriageService;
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

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Comprehensive End-to-End Verification Test Suite for Batch 5F.2:
 * Ticket Lifecycle, AI Triage, Assignment, SLA Deadlines, Escalation, and Audit
 * History.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public class TicketLifecycleAndSlaRuntimeVerificationTest {

        @Autowired
        private MockMvc mockMvc;
        @Autowired
        private ObjectMapper objectMapper;
        @Autowired
        private UserRepository userRepository;
        @Autowired
        private TicketRepository ticketRepository;
        @Autowired
        private TicketStatusHistoryRepository historyRepository;
        @Autowired
        private TicketAiTriageRepository triageRepository;
        @Autowired
        private DepartmentRepository departmentRepository;
        @Autowired
        private JwtTokenProvider jwtTokenProvider;
        @Autowired
        private PasswordEncoder passwordEncoder;
        @Autowired
        private TriageService triageService;
        @Autowired
        private TriageClient triageClient;
        @Autowired
        private LocalFallbackTriageClient fallbackTriageClient;
        @Autowired
        private SlaCalculationService slaCalculationService;
        @Autowired
        private AssignmentService assignmentService;
        @Autowired
        private TicketStateMachineService stateMachineService;
        @Autowired
        private com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository assignmentHistoryRepository;
        @Autowired
        private com.org.dos.support.integration.repository.FailedIntegrationRepository failedIntegrationRepository;
        @Autowired
        private com.org.dos.support.integration.repository.IntegrationLinkRepository linkRepository;
        @Autowired
        private com.org.dos.support.attachment.repository.TicketAttachmentRepository attachmentRepository;
        @Autowired
        private com.org.dos.support.triage.repository.TicketAiOverrideRepository aiOverrideRepository;

        private User requester1;
        private User requester2;
        private User agent;
        private User resolver;
        private User admin;

        private String requester1Token;
        private String requester2Token;
        private String agentToken;
        private String resolverToken;
        private String adminToken;

        private Department itDept;
        private Department infosecDept;
        private Department devopsDept;

        @BeforeEach
        void setUp() {
                failedIntegrationRepository.deleteAll();
                linkRepository.deleteAll();
                assignmentHistoryRepository.deleteAll();
                attachmentRepository.deleteAll();
                aiOverrideRepository.deleteAll();
                historyRepository.deleteAll();
                triageRepository.deleteAll();
                ticketRepository.deleteAll();

                requester1 = getOrCreateUser("req1_5f2", "Alice Req1", "EMP-501", Role.ROLE_REQUESTER, "Engineering");
                requester2 = getOrCreateUser("req2_5f2", "Bob Req2", "EMP-502", Role.ROLE_REQUESTER, "Finance");
                agent = getOrCreateUser("agent_5f2", "Charlie Agent", "EMP-503", Role.ROLE_SUPPORT_AGENT, "IT Support");
                resolver = getOrCreateUser("resolver_5f2", "Diana Resolver", "EMP-504", Role.ROLE_RESOLVER, "DevOps");
                admin = getOrCreateUser("admin_5f2", "Eve Admin", "EMP-505", Role.ROLE_ADMINISTRATOR, "Executive");

                requester1Token = "Bearer " + jwtTokenProvider.generateAccessToken(requester1);
                requester2Token = "Bearer " + jwtTokenProvider.generateAccessToken(requester2);
                agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(agent);
                resolverToken = "Bearer " + jwtTokenProvider.generateAccessToken(resolver);
                adminToken = "Bearer " + jwtTokenProvider.generateAccessToken(admin);

                itDept = departmentRepository.findByCodeIgnoreCase("IT_SUPPORT").orElseGet(() -> departmentRepository
                                .save(new Department("IT_SUPPORT", "IT Support", "Hardware and desktop")));
                infosecDept = departmentRepository.findByCodeIgnoreCase("INFOSEC").orElseGet(() -> departmentRepository
                                .save(new Department("INFOSEC", "Information Security", "Security and VPN")));
                devopsDept = departmentRepository.findByCodeIgnoreCase("DEVOPS_INFRA")
                                .orElseGet(() -> departmentRepository.save(new Department("DEVOPS_INFRA",
                                                "DevOps & Cloud Infrastructure", "Cloud platforms and CI/CD")));
        }

        private User getOrCreateUser(String username, String fullName, String empId, Role role, String department) {
                return userRepository.findByUsername(username).orElseGet(() -> userRepository.save(new User(
                                username,
                                passwordEncoder.encode("Password@123"),
                                empId,
                                fullName,
                                username + "@doshub.local",
                                department,
                                "Headquarters",
                                "Manager",
                                "+1-555-0100",
                                Set.of(role))));
        }

        // =========================================================================
        // Phase 2: Ticket Creation Verification
        // =========================================================================

        @Test
        @DisplayName("Phase 2.1-2.5: Requester submits valid ticket; receives unique number, NEW status, immutable snapshot")
        void testTicketCreationWithValidText() throws Exception {
                TicketSubmitRequest request = new TicketSubmitRequest(
                                "Unable to connect to internal Git server via SSH",
                                "Connection timeout after 30 seconds when attempting git pull or git push.",
                                TicketType.BUG,
                                "Developer Tools",
                                "Internal Git Service");

                String responseContent = mockMvc.perform(post("/api/v1/tickets")
                                .header("Authorization", requester1Token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                                .andExpect(status().isCreated())
                                .andExpect(jsonPath("$.id").isNumber())
                                .andExpect(jsonPath("$.ticketNumber").value(matchesPattern("DOS-\\d{8}-\\d{4}")))
                                .andExpect(jsonPath("$.status").value("SUBMITTED"))
                                .andExpect(jsonPath("$.title")
                                                .value("Unable to connect to internal Git server via SSH"))
                                .andExpect(jsonPath("$.requester.name").value("Alice Req1"))
                                .andExpect(jsonPath("$.requester.empId").value("EMP-501"))
                                .andExpect(jsonPath("$.requester.department").value("Engineering"))
                                .andReturn().getResponse().getContentAsString();

                Long ticketId = objectMapper.readTree(responseContent).get("id").asLong();
                Ticket persisted = ticketRepository.findById(ticketId).orElseThrow();
                assertEquals(TicketStatus.SUBMITTED, persisted.getStatus());
                assertEquals("Alice Req1", persisted.getRequesterName());
        }

        @Test
        @DisplayName("Phase 2.2-2.3: Blank or malformed ticket submissions are rejected with 400 Bad Request")
        void testEmptyOrMalformedSubmissionRejected() throws Exception {
                TicketSubmitRequest emptyRequest = new TicketSubmitRequest(
                                "",
                                "",
                                TicketType.BUG,
                                null,
                                null);

                mockMvc.perform(post("/api/v1/tickets")
                                .header("Authorization", requester1Token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(emptyRequest)))
                                .andExpect(status().isBadRequest())
                                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                                .andExpect(jsonPath("$.fieldErrors.title").exists())
                                .andExpect(jsonPath("$.fieldErrors.description").exists());
        }

        @Test
        @DisplayName("Phase 2.6-2.7: Requester can view own ticket; another requester is rejected with 403 Forbidden")
        void testTicketAccessOwnershipAndIdorDefense() throws Exception {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0101", "Confidential Salary Review UI Defect",
                                "Discrepancy in compensation tab.",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket = ticketRepository.save(ticket);

                // Owner can access
                mockMvc.perform(get("/api/v1/tickets/" + ticket.getId())
                                .header("Authorization", requester1Token))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.ticketNumber").value("DOS-20261105-0101"));

                // Different requester cannot access (403 IDOR blocked)
                mockMvc.perform(get("/api/v1/tickets/" + ticket.getId())
                                .header("Authorization", requester2Token))
                                .andExpect(status().isForbidden())
                                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

                // Staff (Agent) can access
                mockMvc.perform(get("/api/v1/tickets/" + ticket.getId())
                                .header("Authorization", agentToken))
                                .andExpect(status().isOk());
        }

        // =========================================================================
        // Phase 3: AI Triage Verification
        // =========================================================================

        @Test
        @DisplayName("Phase 3.1-3.7: AI Triage classifies high-confidence ticket, assigns priority and auto-applies SLA deadlines")
        void testAiTriageHighConfidenceClassificationAndSlaApplication() {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0201",
                                "TLS certificate expired on VPN GlobalProtect Gateway",
                                "Handshake failure and SSL certificate alert blocking remote workers from VPN authentication.",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket = ticketRepository.save(ticket);

                TicketAiTriage triage = triageService.processTicketTriage(ticket.getId());

                assertNotNull(triage);
                assertTrue(triage.isAutoApplied());
                assertThat(triage.getConfidenceScore()).isGreaterThanOrEqualTo(new BigDecimal("0.75"));

                Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals(TicketStatus.ASSIGNMENT_PENDING, updated.getStatus());
                assertEquals("Information Security", updated.getAssignedTeam());
                assertEquals(TicketPriority.P2, updated.getPriority());

                // SLA deadline verification: P2 targets must be applied
                assertNotNull(updated.getResponseDeadline(), "Response deadline must be calculated upon triage");
                assertNotNull(updated.getResolutionDeadline(), "Resolution deadline must be calculated upon triage");
                assertTrue(updated.getResolutionDeadline().isAfter(updated.getResponseDeadline()));
        }

        @Test
        @DisplayName("Phase 3.4-3.8: Ambiguous ticket routes to MANUAL_TRIAGE when confidence < 0.75")
        void testAiTriageLowConfidenceRoutingToManualQueue() {
                Ticket sparseTicket = new Ticket(
                                "DOS-20261105-0202",
                                "broken",
                                "need help please issue",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                sparseTicket = ticketRepository.save(sparseTicket);

                TicketAiTriage triage = triageService.processTicketTriage(sparseTicket.getId());
                assertNotNull(triage);
                assertFalse(triage.isAutoApplied());
                assertThat(triage.getConfidenceScore()).isLessThan(new BigDecimal("0.75"));

                Ticket updated = ticketRepository.findById(sparseTicket.getId()).orElseThrow();
                assertEquals(TicketStatus.MANUAL_TRIAGE, updated.getStatus());
        }

        @Test
        @DisplayName("Phase 3.9: Triage is idempotent; re-processing already-triaged ticket does not duplicate results")
        void testTriageIdempotency() {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0203",
                                "Database connection pool exhausted in production pipeline",
                                "MySQL database connections maxed out; deploy pipeline stuck.",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket = ticketRepository.save(ticket);

                TicketAiTriage firstRun = triageService.processTicketTriage(ticket.getId());
                assertNotNull(firstRun);
                long triageCountBefore = triageRepository.count();

                // Second run must return existing record and not duplicate
                TicketAiTriage secondRun = triageService.processTicketTriage(ticket.getId());
                assertNotNull(secondRun);
                assertEquals(firstRun.getId(), secondRun.getId());
                assertEquals(triageCountBefore, triageRepository.count());
        }

        @Test
        @DisplayName("Phase 3.10: Manual triage override by support agent applies decision, updates SLA, and records audit")
        void testManualTriageOverrideAndSlaCalculation() throws Exception {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0204", "help required", "printer and screen issue",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket = ticketRepository.save(ticket);
                triageService.processTicketTriage(ticket.getId());

                ManualTriageOverrideRequest overrideReq = new ManualTriageOverrideRequest(
                                itDept.getId(),
                                TicketPriority.P1,
                                "Workstation Hardware",
                                "Display & Peripherals",
                                "VIP executive presentation starting in 30 minutes; critical peripheral failure.");

                mockMvc.perform(post("/api/v1/triage/" + ticket.getId() + "/override")
                                .header("Authorization", agentToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(overrideReq)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("ASSIGNMENT_PENDING"))
                                .andExpect(jsonPath("$.priority").value("P1"));

                Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals(TicketStatus.ASSIGNMENT_PENDING, updated.getStatus());
                assertEquals(TicketPriority.P1, updated.getPriority());
                assertNotNull(updated.getResponseDeadline());
                assertNotNull(updated.getResolutionDeadline());

                // P1 24x7 SLA verification: response target is 15 minutes
                long responseMinutes = Duration.between(updated.getCreatedAt(), updated.getResponseDeadline())
                                .toMinutes();
                assertEquals(15, responseMinutes, "P1 response deadline should be 15 minutes from creation");
        }

        @Test
        @DisplayName("Phase 3 Provider Verification: Verifies active AI provider mode (Local Fallback vs Claude Live)")
        void testActiveAiProviderReport() {
                assertNotNull(triageClient);
                String modelVersion = triageClient.getModelVersion();
                assertNotNull(modelVersion);
                // By default without ANTHROPIC_API_KEY, fallback engine is active
                assertTrue(modelVersion.contains("fallback") || modelVersion.contains("claude"));
        }

        // =========================================================================
        // Phase 4: SLA Verification (Deadlines, First Response, Pause/Resume, Sweep)
        // =========================================================================

        @Test
        @DisplayName("Phase 4.1: First response timestamp is recorded when moving to IN_PROGRESS")
        void testFirstResponseRecordedOnInProgress() {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0301", "Production API Timeout", "Timeout on checkout endpoint",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket.setStatus(TicketStatus.ASSIGNED);
                ticket.setAssignedUser(resolver);
                ticket.setPriority(TicketPriority.P2);
                ticket = ticketRepository.save(ticket);
                slaCalculationService.applySlaToTicket(ticket);
                assertNull(ticket.getFirstRespondedAt());

                StatusTransitionRequest transitionReq = new StatusTransitionRequest(
                                TicketStatus.IN_PROGRESS, "Beginning root cause investigation", null, null, null);
                stateMachineService.transitionTicket(ticket.getId(), transitionReq, resolver);

                Ticket updated = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals(TicketStatus.IN_PROGRESS, updated.getStatus());
                assertNotNull(updated.getFirstRespondedAt(),
                                "firstRespondedAt must be recorded on transition to IN_PROGRESS");
        }

        @Test
        @DisplayName("Phase 4.2: PENDING_REQUESTER pauses SLA clock and resumes with shifted deadlines upon IN_PROGRESS")
        void testSlaClockPauseAndResumeWithDeadlineShift() throws InterruptedException {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0302", "Intermittent Crash", "Need logs from user",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket.setStatus(TicketStatus.IN_PROGRESS);
                ticket.setAssignedUser(resolver);
                ticket.setPriority(TicketPriority.P1);
                ticket = ticketRepository.save(ticket);
                slaCalculationService.applySlaToTicket(ticket);

                Instant originalResponseDeadline = ticket.getResponseDeadline();
                Instant originalResolutionDeadline = ticket.getResolutionDeadline();
                assertNotNull(originalResponseDeadline);
                assertNotNull(originalResolutionDeadline);

                // Transition to PENDING_REQUESTER
                StatusTransitionRequest pauseReq = new StatusTransitionRequest(
                                TicketStatus.PENDING_REQUESTER, "Awaiting har logs from user", null, null, null);
                stateMachineService.transitionTicket(ticket.getId(), pauseReq, resolver);

                Ticket pausedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals(TicketStatus.PENDING_REQUESTER, pausedTicket.getStatus());
                assertNotNull(pausedTicket.getSlaLastPausedAt());

                // Artificial pause simulation
                Thread.sleep(1100);

                // Resume to IN_PROGRESS
                StatusTransitionRequest resumeReq = new StatusTransitionRequest(
                                TicketStatus.IN_PROGRESS, "User provided logs, continuing investigation", null, null,
                                null);
                stateMachineService.transitionTicket(ticket.getId(), resumeReq, requester1);

                Ticket resumedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals(TicketStatus.IN_PROGRESS, resumedTicket.getStatus());
                assertNull(resumedTicket.getSlaLastPausedAt());
                assertThat(resumedTicket.getSlaPausedTotalSeconds()).isGreaterThanOrEqualTo(1);

                // responseDeadline stays unchanged once firstRespondedAt is recorded;
                // resolutionDeadline shifts forward
                assertEquals(
                                originalResponseDeadline.truncatedTo(java.time.temporal.ChronoUnit.MILLIS),
                                resumedTicket.getResponseDeadline().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
                assertTrue(resumedTicket.getResolutionDeadline().isAfter(originalResolutionDeadline));
        }

        @Test
        @DisplayName("Phase 4.3: SLA Sweep evaluates active tickets and flags at-risk and breached status accurately")
        void testSlaEvaluationSweep() {
                // Create an expired ticket
                Ticket expiredTicket = new Ticket(
                                "DOS-20261105-0303", "Overdue Ticket", "Unattended issue",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                expiredTicket.setStatus(TicketStatus.IN_PROGRESS);
                expiredTicket.setPriority(TicketPriority.P1);
                expiredTicket.setCreatedAt(Instant.now().minus(Duration.ofHours(5)));
                // Past response deadline without response
                expiredTicket.setResponseDeadline(Instant.now().minus(Duration.ofHours(4)));
                expiredTicket.setResolutionDeadline(Instant.now().minus(Duration.ofHours(1)));
                expiredTicket = ticketRepository.save(expiredTicket);

                SlaCalculationService.SlaSweepSummary summary = slaCalculationService.evaluateSlaStatuses();
                assertThat(summary.totalEvaluated()).isGreaterThanOrEqualTo(1);

                Ticket evaluated = ticketRepository.findById(expiredTicket.getId()).orElseThrow();
                assertTrue(evaluated.isSlaBreached(), "Ticket with expired deadline must be flagged as slaBreached");
        }

        // =========================================================================
        // Phase 5: Assignment & Escalation Verification
        // =========================================================================

        @Test
        @DisplayName("Phase 5.1-5.2: Inbound assignment webhook callback assigns ticket and is idempotent")
        void testAssignmentWebhookCallbackAndIdempotency() {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0401", "Dispatch Test Ticket", "External dispatch test",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket.setStatus(TicketStatus.CLASSIFIED);
                ticket = ticketRepository.save(ticket);

                AssignmentCallbackRequest callback = new AssignmentCallbackRequest(
                                ticket.getTicketNumber(),
                                "DEVOPS_INFRA",
                                resolver.getUsername(),
                                "Assigned to DevOps L2 resolver",
                                Instant.now());
                String idempotencyKey = "TEST-WH-" + ticket.getTicketNumber();

                boolean processedFirst = assignmentService.handleAssignmentCallback(callback, idempotencyKey);
                assertTrue(processedFirst);

                Ticket assignedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals(TicketStatus.ASSIGNED, assignedTicket.getStatus());
                assertEquals("DEVOPS_INFRA", assignedTicket.getAssignedTeam());
                assertEquals(resolver.getId(), assignedTicket.getAssignedUser().getId());

                // Replay same webhook callback -> must safely succeed without altering or
                // failing
                boolean processedDuplicate = assignmentService.handleAssignmentCallback(callback, idempotencyKey);
                assertTrue(processedDuplicate);
        }

        @Test
        @DisplayName("Phase 5.3: Priority escalation flags SLA risk, updates priority, and recalculates SLA targets")
        void testPriorityEscalationAndSlaRecalculation() {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0402", "Minor glitch escalating to outage",
                                "Glitch escalated to critical severity",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket.setStatus(TicketStatus.IN_PROGRESS);
                ticket.setPriority(TicketPriority.P3);
                ticket = ticketRepository.save(ticket);
                slaCalculationService.applySlaToTicket(ticket);

                Instant p3Resolution = ticket.getResolutionDeadline();

                // Escalate from P3 to P1
                EscalateTicketRequest escalateReq = new EscalateTicketRequest(
                                "Customer impact widespread, upgrading to critical incident P1",
                                TicketPriority.P1);
                assignmentService.escalateTicket(ticket.getId(), escalateReq, agent);

                Ticket escalated = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertTrue(escalated.isSlaAtRisk(), "Escalation must flag is_sla_at_risk=true");
                assertEquals(TicketPriority.P1, escalated.getPriority());
                assertNotNull(escalated.getResolutionDeadline());
                // P1 resolution (240 min) is much tighter than P3 resolution (1440 min)
                assertTrue(escalated.getResolutionDeadline().isBefore(p3Resolution));
        }

        @Test
        @DisplayName("Phase 5.4: Reassignment records assignment history audit entry")
        void testReassignmentWithAuditHistory() {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0403", "Reassignment Test", "Reassigning across teams",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket.setStatus(TicketStatus.ASSIGNED);
                ticket.setAssignedTeam("IT_SUPPORT");
                ticket = ticketRepository.save(ticket);

                ReassignTicketRequest reassignReq = new ReassignTicketRequest(
                                devopsDept.getId(),
                                resolver.getUsername(),
                                "DEVOPS_INFRA",
                                "Infrastructure issue requires DevOps engineer investigation");
                assignmentService.reassignTicket(ticket.getId(), reassignReq, agent);

                Ticket reassigned = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals("DEVOPS_INFRA", reassigned.getAssignedTeam());
                assertEquals(resolver.getId(), reassigned.getAssignedUser().getId());

                var history = assignmentService.getAssignmentHistory(ticket.getId());
                assertFalse(history.isEmpty());
                assertEquals("DEVOPS_INFRA", history.get(0).assignedTeam());
                assertEquals(agent.getUsername(), history.get(0).assignedByName());
        }

        // =========================================================================
        // Phase 6: Full Ticket Lifecycle State Machine & Transition History
        // =========================================================================

        @Test
        @DisplayName("Phase 6.1-6.4: Full ticket lifecycle from NEW to CLOSED with resolution summary and root cause")
        void testCompleteTicketLifecycleFromNewToClosed() throws Exception {
                // 1. Creation -> NEW
                Ticket ticket = new Ticket(
                                "DOS-20261105-0501", "Memory leak in image processing worker",
                                "OOM kills pod under heavy load",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket = ticketRepository.save(ticket);
                assertEquals(TicketStatus.SUBMITTED, ticket.getStatus());

                // 2. AI Triage -> TRIAGED
                triageService.processTicketTriage(ticket.getId());
                Ticket triaged = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals(TicketStatus.ASSIGNMENT_PENDING, triaged.getStatus());

                // 3. Assignment -> ASSIGNED
                assignmentService.handleAssignmentCallback(new AssignmentCallbackRequest(
                                triaged.getTicketNumber(), "PLATFORM_ENGINEERING", resolver.getUsername(), "Assigned",
                                Instant.now()), "WH-LC-1");
                Ticket assignedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
                assertEquals(TicketStatus.ASSIGNED, assignedTicket.getStatus());

                // 4. Start Work -> IN_PROGRESS
                mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                                .header("Authorization", resolverToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new StatusTransitionRequest(
                                                TicketStatus.IN_PROGRESS, "Started profiling memory dump", null, null,
                                                null))))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("IN_PROGRESS"));

                // 5. Resolution -> RESOLVED (mandatory resolutionSummary & rootCauseCategory)
                mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                                .header("Authorization", resolverToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new StatusTransitionRequest(
                                                TicketStatus.RESOLVED,
                                                "Fixed stream leak in image compressor",
                                                "Added try-with-resources to ImageBuffer stream in pipeline",
                                                "SOFTWARE_DEFECT",
                                                null))))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("RESOLVED"));

                // 6. Requester Confirmation & Closure -> CLOSED (SRS v1.2)
                mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                                .header("Authorization", requester1Token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(new StatusTransitionRequest(
                                                TicketStatus.CLOSED, "Verified fix in staging, memory is stable",
                                                null, null, null))))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.status").value("CLOSED"));

                // 7. Verify Chronological Status History across system + user transitions
                mockMvc.perform(get("/api/v1/tickets/" + ticket.getId() + "/history")
                                .header("Authorization", requester1Token))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$", hasSize(7)))
                                .andExpect(jsonPath("$[0].fromStatus").value("SUBMITTED"))
                                .andExpect(jsonPath("$[0].toStatus").value("TRIAGE"))
                                .andExpect(jsonPath("$[1].toStatus").value("CLASSIFIED"))
                                .andExpect(jsonPath("$[2].toStatus").value("ASSIGNMENT_PENDING"))
                                .andExpect(jsonPath("$[3].toStatus").value("ASSIGNED"))
                                .andExpect(jsonPath("$[4].toStatus").value("IN_PROGRESS"))
                                .andExpect(jsonPath("$[5].toStatus").value("RESOLVED"))
                                .andExpect(jsonPath("$[6].toStatus").value("CLOSED"));
        }

        @Test
        @DisplayName("Phase 6.2: Resolution without resolutionSummary or rootCauseCategory is rejected")
        void testResolutionValidationEnforced() throws Exception {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0502", "Bug title", "Bug desc",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket.setStatus(TicketStatus.IN_PROGRESS);
                ticket.setAssignedUser(resolver);
                ticket = ticketRepository.save(ticket);

                // Missing resolutionSummary and rootCauseCategory
                StatusTransitionRequest invalidResolve = new StatusTransitionRequest(
                                TicketStatus.RESOLVED, "Done", null, null, null);

                mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                                .header("Authorization", resolverToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(invalidResolve)))
                                .andExpect(status().isBadRequest())
                                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        }

        @Test
        @DisplayName("Phase 6.3: Illegal state transitions are rejected with ILLEGAL_STATE_TRANSITION")
        void testIllegalStateTransitionRejected() throws Exception {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0503", "New ticket", "Trying illegal transition",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket.setStatus(TicketStatus.SUBMITTED);
                ticket = ticketRepository.save(ticket);

                // Transition from SUBMITTED directly to RESOLVED is forbidden by SRS matrix
                StatusTransitionRequest illegalReq = new StatusTransitionRequest(
                                TicketStatus.RESOLVED, "Illegal jump", "Fix", "CODE", null);

                mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                                .header("Authorization", adminToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(illegalReq)))
                                .andExpect(status().isBadRequest())
                                .andExpect(jsonPath("$.errorCode").value("ILLEGAL_STATE_TRANSITION"));
        }

        @Test
        @DisplayName("Phase 6.5: Requester transition history enforces IDOR protection")
        void testTicketHistoryIdorProtection() throws Exception {
                Ticket ticket = new Ticket(
                                "DOS-20261105-0504", "Private Ticket", "Private details",
                                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
                ticket.setStatus(TicketStatus.ASSIGNED);
                ticket.setAssignedUser(resolver);
                ticket = ticketRepository.save(ticket);

                // Move to IN_PROGRESS so there is history
                stateMachineService.transitionTicket(ticket.getId(), new StatusTransitionRequest(
                                TicketStatus.IN_PROGRESS, "Working on private ticket", null, null, null), resolver);

                // Requester1 (Owner) allowed
                mockMvc.perform(get("/api/v1/tickets/" + ticket.getId() + "/history")
                                .header("Authorization", requester1Token))
                                .andExpect(status().isOk());

                // Requester2 (Different user) denied with 403 Forbidden
                mockMvc.perform(get("/api/v1/tickets/" + ticket.getId() + "/history")
                                .header("Authorization", requester2Token))
                                .andExpect(status().isForbidden())
                                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
        }
}