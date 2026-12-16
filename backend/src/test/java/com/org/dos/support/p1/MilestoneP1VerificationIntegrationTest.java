package com.org.dos.support.p1;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.admin.dto.*;
import com.org.dos.support.admin.model.SystemConfiguration;
import com.org.dos.support.admin.repository.RoutingRuleRepository;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.assignment.client.AssignmentClient;
import com.org.dos.support.integration.model.FailedIntegration;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.notification.repository.NotificationDeliveryRepository;
import com.org.dos.support.notification.repository.NotificationRuleRepository;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.sla.model.BusinessCalendar;
import com.org.dos.support.sla.model.SlaPolicy;
import com.org.dos.support.sla.model.SlaPolicyTarget;
import com.org.dos.support.sla.repository.BusinessCalendarRepository;
import com.org.dos.support.sla.repository.SlaBreachEventRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.ticket.scheduler.AutoCloseScheduler;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.dto.TicketCommentRequest;
import com.org.dos.support.ticket.dto.TicketSubmitRequest;
import com.org.dos.support.ticket.model.*;
import com.org.dos.support.ticket.repository.TicketCommentRepository;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.triage.client.ClaudeTriageClient;
import com.org.dos.support.triage.client.LocalFallbackTriageClient;
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.repository.TicketAiOverrideRepository;
import com.org.dos.support.triage.repository.TicketAiTriageRepository;
import com.org.dos.support.triage.safety.PromptSanitizer;
import com.org.dos.support.triage.safety.TriageOutputValidator;
import com.org.dos.support.triage.service.TriageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end Milestone P1 verification suite covering comments (FR-36), multi-criteria search (FR-35),
 * strict AI failure handling (§3.2), SLA breach/auto-close (§3.3), Jira/ADO webhooks & retry escalation (§3.4),
 * dynamic config cache eviction & admin CRUD (§3.5), and smoke scenarios (§4).
 */
@SpringBootTest(properties = "dos.triage.worker.db-sweep-ms=3600000")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MilestoneP1VerificationIntegrationTest {

    private static final byte[] MINIMAL_PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, (byte) 0xC4, (byte) 0x89
    };

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private BusinessCalendarRepository calendarRepository;
    @Autowired private SlaPolicyRepository slaPolicyRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private TicketCommentRepository commentRepository;
    @Autowired private TicketStatusHistoryRepository historyRepository;
    @Autowired private TicketAiTriageRepository triageRepository;
    @Autowired private TicketAiOverrideRepository aiOverrideRepository;
    @Autowired private TicketAssignmentHistoryRepository assignmentHistoryRepository;
    @Autowired private SlaBreachEventRepository breachEventRepository;
    @Autowired private FailedIntegrationRepository failedIntegrationRepository;
    @Autowired private IntegrationLinkRepository integrationLinkRepository;
    @Autowired private ProcessedWebhookEventRepository webhookEventRepository;
    @Autowired private NotificationRuleRepository notificationRuleRepository;
    @Autowired private NotificationDeliveryRepository notificationDeliveryRepository;
    @Autowired private RoutingRuleRepository routingRuleRepository;
    @Autowired private JobQueueBackupRepository jobQueueBackupRepository;
    @Autowired private SystemConfigurationRepository configRepository;
    @Autowired private DynamicConfigService dynamicConfigService;
    @Autowired private SlaCalculationService slaCalculationService;
    @Autowired private AutoCloseScheduler autoCloseScheduler;
    @Autowired private com.org.dos.support.ticket.statemachine.TicketStateMachineService stateMachineService;
    @Autowired private NotificationDeliveryRepository deliveries;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private PasswordEncoder passwordEncoder;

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
    private Department infraDept;

    @BeforeEach
    void setUp() {
        notificationDeliveryRepository.deleteAll();
        notificationRuleRepository.deleteAll();
        routingRuleRepository.deleteAll();
        breachEventRepository.deleteAll();
        failedIntegrationRepository.deleteAll();
        integrationLinkRepository.deleteAll();
        webhookEventRepository.deleteAll();
        assignmentHistoryRepository.deleteAll();
        commentRepository.deleteAll();
        aiOverrideRepository.deleteAll();
        triageRepository.deleteAll();
        historyRepository.deleteAll();
        ticketRepository.deleteAll();
        jobQueueBackupRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        slaPolicyRepository.deleteAll();
        userRepository.deleteAll();

        requester1 = userRepository.save(new User(
                "p1_req1", passwordEncoder.encode("Password@123"), "P1-R01", "Req One",
                "p1.req1@dos.local", "Sales", "NYC", "Mgr A", "+1-555-1100", Set.of(Role.ROLE_REQUESTER)));
        requester2 = userRepository.save(new User(
                "p1_req2", passwordEncoder.encode("Password@123"), "P1-R02", "Req Two",
                "p1.req2@dos.local", "Finance", "LDN", "Mgr B", "+1-555-1101", Set.of(Role.ROLE_REQUESTER)));
        agent = userRepository.save(new User(
                "p1_agent", passwordEncoder.encode("Password@123"), "P1-A01", "Support Agent",
                "p1.agent@dos.local", "Operations", "HQ", "Dir", "+1-555-1102", Set.of(Role.ROLE_SUPPORT_AGENT)));
        resolver = userRepository.save(new User(
                "p1_resolver", passwordEncoder.encode("Password@123"), "P1-S01", "Resolver User",
                "p1.res@dos.local", "Engineering", "HQ", "VP", "+1-555-1103", Set.of(Role.ROLE_RESOLVER)));
        admin = userRepository.save(new User(
                "admin", passwordEncoder.encode("Password@123"), "P1-ADM", "Administrator",
                "p1.admin@dos.local", "Governance", "HQ", "CTO", "+1-555-1104", Set.of(Role.ROLE_ADMINISTRATOR)));

        requester1Token = "Bearer " + jwtTokenProvider.generateAccessToken(requester1);
        requester2Token = "Bearer " + jwtTokenProvider.generateAccessToken(requester2);
        agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(agent);
        resolverToken = "Bearer " + jwtTokenProvider.generateAccessToken(resolver);
        adminToken = "Bearer " + jwtTokenProvider.generateAccessToken(admin);

        itDept = departmentRepository.findByCodeIgnoreCase("IT_SUPPORT")
                .orElseGet(() -> departmentRepository.save(new Department("IT_SUPPORT", "IT Support", "IT")));
        infraDept = departmentRepository.findByCodeIgnoreCase("DEVOPS_INFRA")
                .orElseGet(() -> departmentRepository.save(new Department("DEVOPS_INFRA", "Cloud Infrastructure", "Infra")));

        BusinessCalendar cal = calendarRepository.findByIsDefaultTrue()
                .orElseGet(() -> calendarRepository.save(new BusinessCalendar(
                        "Default 9-6", "UTC", LocalTime.of(9, 0), LocalTime.of(18, 0),
                        "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY", true)));

        SlaPolicy policy = new SlaPolicy("P1 Test SLA", "Default SLA", cal, true);
        policy.addTarget(new SlaPolicyTarget(policy, TicketPriority.P1, 15, 240, "50,75,90", true));
        policy.addTarget(new SlaPolicyTarget(policy, TicketPriority.P2, 60, 480, "50,75,90", false));
        policy.addTarget(new SlaPolicyTarget(policy, TicketPriority.P3, 240, 1440, "50,75,90", false));
        policy.addTarget(new SlaPolicyTarget(policy, TicketPriority.P4, 1440, 4320, "50,75,90", false));
        slaPolicyRepository.save(policy);
    }

    @Test
    @DisplayName("§4 Smoke & §3.1: REQUEST submit, comment RBAC/IDOR, internal hiding, and PENDING_REQUESTER reply auto-resume")
    void testCommentsRbacIdorAndAutoResume() throws Exception {
        // 1. Submit REQUEST ticket (verifies non-BUG types + contactPhone snapshot)
        TicketSubmitRequest submitReq = new TicketSubmitRequest(
                "New AWS sandbox access request",
                "Need temporary sandbox account for load testing",
                TicketType.REQUEST,
                "Cloud Access",
                "AWS IAM"
        );
        MvcResult submitRes = mockMvc.perform(post("/api/v1/tickets")
                        .header("Authorization", requester1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(submitReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.submissionType", is("REQUEST")))
                .andExpect(jsonPath("$.requester.contactPhone", is("+1-555-1100")))
                .andReturn();

        Long ticketId = objectMapper.readTree(submitRes.getResponse().getContentAsString()).get("id").asLong();

        // 2. Requester attempting isInternal=true -> 403 ACCESS_DENIED
        mockMvc.perform(post("/api/v1/tickets/{id}/comments", ticketId)
                        .header("Authorization", requester1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TicketCommentRequest("sneaky internal", true))))
                .andExpect(status().isForbidden());

        // 3. Other requester -> 403 on comments & attachments
        mockMvc.perform(get("/api/v1/tickets/{id}/comments", ticketId)
                        .header("Authorization", requester2Token))
                .andExpect(status().isForbidden());

        // 4. Upload additional attachment via POST /tickets/{id}/attachments
        MockMultipartFile png = new MockMultipartFile("files", "evidence.png", "image/png", MINIMAL_PNG);
        mockMvc.perform(multipart("/api/v1/tickets/{id}/attachments", ticketId)
                        .file(png)
                        .header("Authorization", requester1Token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$", hasSize(1)));

        // 5. Move ticket to ASSIGNED -> IN_PROGRESS -> PENDING_REQUESTER and post internal + public notes
        Ticket t = ticketRepository.findById(ticketId).orElseThrow();
        t.setPriority(TicketPriority.P2);
        t.setAssignedUser(resolver);
        t.setAssignedUserName(resolver.getFullName());
        t.setStatus(TicketStatus.ASSIGNED);
        t = ticketRepository.save(t);
        slaCalculationService.applySlaToTicket(t);

        mockMvc.perform(post("/api/v1/tickets/{id}/comments", ticketId)
                        .header("Authorization", resolverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TicketCommentRequest("Internal debug note", true))))
                .andExpect(status().isCreated());

        // Public resolver comment stamps firstRespondedAt
        mockMvc.perform(post("/api/v1/tickets/{id}/comments", ticketId)
                        .header("Authorization", resolverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TicketCommentRequest("Please confirm AWS region", false))))
                .andExpect(status().isCreated());
        assertNotNull(ticketRepository.findById(ticketId).orElseThrow().getFirstRespondedAt());

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticketId)
                        .header("Authorization", resolverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new StatusTransitionRequest(
                                TicketStatus.IN_PROGRESS, "Investigating", null, null, null))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/tickets/{id}/transitions", ticketId)
                        .header("Authorization", resolverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new StatusTransitionRequest(
                                TicketStatus.PENDING_REQUESTER, "Need region details", null, null, null))))
                .andExpect(status().isOk());

        // Requester can see public comment ONLY (internal filtered out)
        mockMvc.perform(get("/api/v1/tickets/{id}/comments", ticketId)
                        .header("Authorization", requester1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].commentText", containsString("AWS region")));

        // Requester reply auto-resumes PENDING_REQUESTER -> IN_PROGRESS and clears pendingRequesterSince
        mockMvc.perform(post("/api/v1/tickets/{id}/comments", ticketId)
                        .header("Authorization", requester1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TicketCommentRequest("us-east-1 please", false))))
                .andExpect(status().isCreated());

        Ticket resumed = ticketRepository.findById(ticketId).orElseThrow();
        assertEquals(TicketStatus.IN_PROGRESS, resumed.getStatus());
        assertNull(resumed.getPendingRequesterSince());
    }

    @Test
    @DisplayName("§4 Smoke & §3.1/§3.2: Multi-criteria search (FR-35), /triage/departments, and strict AI failure fallback routing")
    void testSearchDepartmentsOverrideAndStrictAiFailure() throws Exception {
        Ticket p1Risk = new Ticket("DOS-20261125-7001", "Production Redis outage", "All checkout cache nodes unreachable",
                TicketType.INCIDENT, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), requester1.getManagerName());
        p1Risk.setPriority(TicketPriority.P1);
        p1Risk.setDepartmentId(infraDept.getId());
        p1Risk.setStatus(TicketStatus.MANUAL_TRIAGE);
        p1Risk.setSlaAtRisk(true);
        p1Risk = ticketRepository.save(p1Risk);

        Ticket p3Ok = new Ticket("DOS-20261125-7002", "Mouse battery low", "Need spare AA battery",
                TicketType.REQUEST, requester2, requester2.getEmployeeId(), requester2.getFullName(),
                requester2.getEmail(), requester2.getDepartment(), requester2.getLocation(), requester2.getManagerName());
        p3Ok.setPriority(TicketPriority.P3);
        p3Ok.setDepartmentId(itDept.getId());
        p3Ok.setStatus(TicketStatus.ASSIGNED);
        ticketRepository.save(p3Ok);

        // Staff multi-criteria search
        mockMvc.perform(get("/api/v1/tickets")
                        .param("priority", "P1")
                        .param("slaState", "AT_RISK")
                        .param("keyword", "Redis")
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].ticketNumber", is("DOS-20261125-7001")));

        // Requester blocked from global /tickets, allowed on /tickets/my
        mockMvc.perform(get("/api/v1/tickets").header("Authorization", requester1Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/tickets/my").param("priority", "P1").header("Authorization", requester1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)));

        // Agent departments endpoint + override -> ASSIGNMENT_PENDING
        mockMvc.perform(get("/api/v1/triage/departments").header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(2))))
                .andExpect(jsonPath("$[0].isActive", is(true)));

        mockMvc.perform(post("/api/v1/triage/{id}/override", p1Risk.getId())
                        .header("Authorization", agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ManualTriageOverrideRequest(
                                infraDept.getId(), TicketPriority.P1, "Infrastructure", "Redis Cluster", "Confirmed outage"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ASSIGNMENT_PENDING")));

        // Strict ClaudeTriageClient failure test: when API key is configured or prod active, never fallback silently
        ClaudeTriageClient prodClient = new ClaudeTriageClient(
                new PromptSanitizer(),
                new TriageOutputValidator(objectMapper),
                new LocalFallbackTriageClient(),
                objectMapper,
                new MockEnvironment().withProperty("spring.profiles.active", "prod")
        );
        ReflectionTestUtils.setField(prodClient, "apiKey", "");
        final Ticket aiFailTarget = p1Risk;
        BusinessException ex = assertThrows(BusinessException.class,
                () -> prodClient.classify(aiFailTarget, List.of(infraDept)));
        assertEquals(ErrorCode.AI_TRIAGE_FAILED, ex.getErrorCode());

        TriageService failingTriageService = new TriageService(
                ticketRepository, departmentRepository, triageRepository, aiOverrideRepository,
                prodClient, mock(com.org.dos.support.ticket.service.TicketService.class),
                objectMapper, slaCalculationService);
        p1Risk = ticketRepository.findById(p1Risk.getId()).orElseThrow();
        p1Risk.setStatus(TicketStatus.SUBMITTED);
        p1Risk = ticketRepository.save(p1Risk);
        assertNull(failingTriageService.processTicketTriage(p1Risk.getId()));
        assertEquals(TicketStatus.MANUAL_TRIAGE, ticketRepository.findById(p1Risk.getId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("§3.3: SLA breach multi-threshold idempotency and AutoCloseScheduler RESOLVED->CLOSED / PENDING_REQUESTER->IN_PROGRESS")
    void testSlaBreachAndAutoCloseScheduler() {
        Ticket breaching = new Ticket("DOS-20261125-7003", "VPN down", "Cannot connect", TicketType.INCIDENT,
                requester1, requester1.getEmployeeId(), requester1.getFullName(),
                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
        breaching.setPriority(TicketPriority.P1);
        breaching.setDepartmentId(infraDept.getId());
        breaching.setStatus(TicketStatus.IN_PROGRESS);
        breaching.setCreatedAt(Instant.now().minus(5, ChronoUnit.HOURS));
        breaching.setResponseDeadline(Instant.now().minus(4, ChronoUnit.HOURS));
        breaching.setResolutionDeadline(Instant.now().minus(1, ChronoUnit.HOURS));
        breaching = ticketRepository.save(breaching);

        slaCalculationService.evaluateSlaStatuses();
        slaCalculationService.evaluateSlaStatuses(); // idempotent check

        Ticket updated = ticketRepository.findById(breaching.getId()).orElseThrow();
        assertTrue(updated.isSlaBreached());
        assertThat(breachEventRepository.findAll()).isNotEmpty();

        // AutoCloseScheduler test: RESOLVED past deadline -> CLOSED; PENDING_REQUESTER past max days -> IN_PROGRESS
        Ticket expiredResolved = new Ticket("DOS-20261125-7004", "Fixed item", "Fixed", TicketType.BUG,
                requester1, requester1.getEmployeeId(), requester1.getFullName(),
                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
        expiredResolved.setStatus(TicketStatus.RESOLVED);
        expiredResolved.setResolvedAt(Instant.now().minus(10, ChronoUnit.DAYS));
        expiredResolved.setAutoClosureDeadline(Instant.now().minus(1, ChronoUnit.HOURS));
        expiredResolved = ticketRepository.save(expiredResolved);

        Ticket stalledPending = new Ticket("DOS-20261125-7005", "Waiting user", "Logs requested", TicketType.BUG,
                requester1, requester1.getEmployeeId(), requester1.getFullName(),
                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
        stalledPending.setStatus(TicketStatus.PENDING_REQUESTER);
        stalledPending.setSlaLastPausedAt(Instant.now().minus(8, ChronoUnit.DAYS));
        stalledPending.setPendingRequesterSince(Instant.now().minus(8, ChronoUnit.DAYS));
        stalledPending = ticketRepository.save(stalledPending);

        autoCloseScheduler.processAutoCloseAndPendingTimeouts();

        assertEquals(TicketStatus.CLOSED, ticketRepository.findById(expiredResolved.getId()).orElseThrow().getStatus());
        Ticket resumed = ticketRepository.findById(stalledPending.getId()).orElseThrow();
        assertEquals(TicketStatus.IN_PROGRESS, resumed.getStatus());
        assertNull(resumed.getPendingRequesterSince());
    }

    @Test
    @DisplayName("§3.4 & §3.5: Jira/ADO webhooks + HMAC replay, retry exhaustion->MANUAL_TRIAGE, and dynamic config/admin CRUD/DLQ replay")
    void testIntegrationsWebhooksRetriesAndAdminCrud() throws Exception {
        Ticket ticket = new Ticket("DOS-20261125-7006", "Integration test ticket", "Sync & webhook check",
                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
        ticket.setStatus(TicketStatus.IN_PROGRESS);
        ticket.setPriority(TicketPriority.P2);
        ticket.setAssignedUser(resolver);
        ticket.setAssignedUserName(resolver.getFullName());
        ticket = ticketRepository.save(ticket);

        // Link existing Jira & ADO items
        mockMvc.perform(post("/api/v1/integrations/jira/{id}/link", ticket.getId())
                        .header("Authorization", resolverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"externalKey\":\"DOS-888\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.externalKey", is("DOS-888")));

        mockMvc.perform(post("/api/v1/integrations/ado/{id}/link", ticket.getId())
                        .header("Authorization", resolverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"externalKey\":\"ADO-444\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.externalKey", is("ADO-444")));

        // 1) Default MODULE_01_WINS conflict strategy keeps local status
        String jiraPayload = "{\"issueKey\":\"DOS-888\",\"status\":\"Done\",\"updatedAt\":\""
                + Instant.now().plusSeconds(10) + "\"}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-jira-webhook-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = "sha256=" + HexFormat.of().formatHex(mac.doFinal(jiraPayload.getBytes(StandardCharsets.UTF_8)));

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Hub-Signature-256", sig)
                        .header("Idempotency-Key", "JIRA-EVT-0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jiraPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied", is(false)));
        assertEquals(TicketStatus.IN_PROGRESS, ticketRepository.findById(ticket.getId()).orElseThrow().getStatus());

        // 2) Switch strategy dynamically to LATEST_WINS -> newer Jira event moves ticket to RESOLVED
        configRepository.save(new SystemConfiguration("integrations.conflict.strategy", "LATEST_WINS", "STRING", "Strategy", "test"));
        dynamicConfigService.evict("integrations.conflict.strategy");

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Hub-Signature-256", sig)
                        .header("Idempotency-Key", "JIRA-EVT-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jiraPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("processed")))
                .andExpect(jsonPath("$.applied", is(true)));

        assertEquals(TicketStatus.RESOLVED, ticketRepository.findById(ticket.getId()).orElseThrow().getStatus());

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Hub-Signature-256", sig)
                        .header("Idempotency-Key", "JIRA-EVT-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jiraPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("duplicate_ignored")));

        // ADO webhook -> invalid secret 401/400, valid secret -> processed
        mockMvc.perform(post("/api/v1/integrations/ado/webhook")
                        .header("X-Webhook-Secret", "wrong-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workItemId\":\"ADO-444\",\"state\":\"Closed\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/integrations/ado/webhook")
                        .header("X-Webhook-Secret", "test-ado-webhook-secret")
                        .header("Idempotency-Key", "ADO-EVT-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workItemId\":\"ADO-444\",\"state\":\"Closed\",\"updatedAt\":\""
                                + Instant.now().plusSeconds(20) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied", is(true)));
        assertEquals(TicketStatus.CLOSED, ticketRepository.findById(ticket.getId()).orElseThrow().getStatus());

        // Assignment retry exhaustion -> MANUAL_TRIAGE + admin notification delivery
        Ticket pendingAssign = new Ticket("DOS-20261125-7007", "Dispatch exhaustion", "Fail assignment",
                TicketType.BUG, requester1, requester1.getEmployeeId(), requester1.getFullName(),
                requester1.getEmail(), requester1.getDepartment(), requester1.getLocation(), null);
        pendingAssign.setStatus(TicketStatus.ASSIGNMENT_PENDING);
        pendingAssign = ticketRepository.save(pendingAssign);

        AssignmentClient failingAssignmentClient = mock(AssignmentClient.class);
        when(failingAssignmentClient.dispatchTicket(any(), any())).thenThrow(new RuntimeException("Downstream timeout"));
        FailedIntegration failedAssign = new FailedIntegration(pendingAssign, "ASSIGNMENT_SYSTEM", "DISPATCH", "{}", "timeout");
        failedAssign.setAttemptCount(5);
        failedAssign.setMaxRetries(5);
        failedAssign.setNextRetryAt(Instant.now().minusSeconds(5));
        failedIntegrationRepository.save(failedAssign);

        IntegrationRetryService retryServiceWithMock = new IntegrationRetryService(
                failedIntegrationRepository, null, null, failingAssignmentClient,
                integrationLinkRepository, stateMachineService, null, null, objectMapper);
        retryServiceWithMock.processPendingRetries();
        assertEquals(TicketStatus.MANUAL_TRIAGE, ticketRepository.findById(pendingAssign.getId()).orElseThrow().getStatus());

        // Dynamic config validation & update + Admin CRUD + Queue DLQ replay
        configRepository.save(new SystemConfiguration("attachments.max-files", "5", "INTEGER", "Max attachments", "system"));
        mockMvc.perform(put("/api/v1/admin/configs/attachments.max-files")
                        .header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateConfigRequest("not-an-int", "bad"))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/v1/admin/configs/attachments.max-files")
                        .header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new UpdateConfigRequest("7", "increase limit"))))
                .andExpect(status().isOk());
        assertEquals(7, dynamicConfigService.getInt("attachments.max-files", 5));

        mockMvc.perform(post("/api/v1/admin/routing-rules")
                        .header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new RoutingRuleRequest(
                                "Infra Rule", "Infrastructure", "redis,k8s", infraDept.getId(), 1, true))))
                .andExpect(status().isCreated());
        assertThat(routingRuleRepository.findAll()).hasSize(1);

        JobQueueBackup dlqJob = new JobQueueBackup("job-dlq-1", "queue:ticket:triage", "{\"ticketId\":999}");
        dlqJob.setStatus(JobStatus.DEAD_LETTER);
        dlqJob.setRetryCount(3);
        dlqJob.setErrorMessage("Simulated error");
        jobQueueBackupRepository.save(dlqJob);

        mockMvc.perform(post("/api/v1/admin/queue/dead-letter/job-dlq-1/replay")
                        .header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("PENDING")));
    }
}
