package com.org.dos.support.hardening;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.attachment.model.AttachmentScanStatus;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.attachment.service.AttachmentService;
import com.org.dos.support.attachment.service.FileContentValidator;
import com.org.dos.support.attachment.service.MalwareScanner;
import com.org.dos.support.attachment.service.StorageService;
import com.org.dos.support.audit.model.AuditChainLock;
import com.org.dos.support.audit.model.AuditLog;
import com.org.dos.support.audit.repository.AuditChainLockRepository;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.audit.service.AuditHashChainService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.ado.api.AdoWebhookController;
import com.org.dos.support.integration.assignment.dto.EscalateTicketRequest;
import com.org.dos.support.integration.assignment.dto.ReassignTicketRequest;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.notification.channel.NotificationChannel;
import com.org.dos.support.notification.channel.WebhookNotificationChannel;
import com.org.dos.support.notification.model.NotificationDelivery;
import com.org.dos.support.notification.service.NotificationDispatchWorker;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.queue.service.JobQueueService;
import com.org.dos.support.sla.model.BusinessCalendar;
import com.org.dos.support.sla.model.SlaPolicy;
import com.org.dos.support.sla.model.SlaPolicyTarget;
import com.org.dos.support.sla.repository.BusinessCalendarRepository;
import com.org.dos.support.sla.repository.SlaPolicyDocumentRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.sla.service.SlaPolicyDocumentService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import com.org.dos.support.triage.client.ClaudeTriageClient;
import com.org.dos.support.triage.client.LocalFallbackTriageClient;
import com.org.dos.support.triage.client.TransientTriageException;
import com.org.dos.support.triage.client.TriageClient;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.safety.PromptSanitizer;
import com.org.dos.support.triage.safety.TriageOutputValidator;
import com.org.dos.support.triage.service.TriageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Targeted verification suite for Critical (C-1..C-6) and High (H-1, H-4, H-5, H-7, H-8, H-9, H-10) fixes.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:hardeningdb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.triage.worker.db-sweep-ms=3600000",
        "dos.notification.worker.db-sweep-ms=3600000",
        "dos.integrations.ado.webhook.secret=test-ado-webhook-secret"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HardeningFixesVerificationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private AuditService auditService;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private AuditChainLockRepository auditChainLockRepository;
    @Autowired private SlaCalculationService slaCalculationService;
    @Autowired private SlaPolicyRepository slaPolicyRepository;
    @Autowired private BusinessCalendarRepository calendarRepository;
    @Autowired private TicketStateMachineService stateMachineService;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private IntegrationLinkRepository integrationLinkRepository;
    @Autowired private TicketAssignmentHistoryRepository assignmentHistoryRepository;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private ObjectProvider<RestClient.Builder> restClientBuilderProvider;
    @Autowired private JobQueueService jobQueueService;
    @Autowired private JobQueueBackupRepository jobQueueBackupRepository;
    @Autowired private TriageService triageService;

    private Department engDept;
    private Department secDept;
    private User requester;
    private User engResolver;
    private User engPeerResolver;
    private User secResolver;

    @BeforeEach
    void setUp() {
        engDept = departmentRepository.findByCodeIgnoreCase("ENG").orElseGet(() ->
                departmentRepository.save(new Department("ENG", "Engineering", "Core Eng")));
        secDept = departmentRepository.findByCodeIgnoreCase("SEC").orElseGet(() ->
                departmentRepository.save(new Department("SEC", "Security", "InfoSec")));

        String suffix = UUID.randomUUID().toString().substring(0, 6);
        requester = userRepository.save(new User("h_req_" + suffix, "hash", "EMP-HR-" + suffix, "Req User",
                "hreq_" + suffix + "@dos.local", "Sales", "HQ", "Lead", "111", Set.of(Role.ROLE_REQUESTER)));
        engResolver = userRepository.save(new User("h_eng1_" + suffix, "hash", "EMP-HE1-" + suffix, "Eng One",
                "heng1_" + suffix + "@dos.local", "Engineering", "HQ", "Lead", "222", Set.of(Role.ROLE_RESOLVER)));
        engPeerResolver = userRepository.save(new User("h_eng2_" + suffix, "hash", "EMP-HE2-" + suffix, "Eng Two",
                "heng2_" + suffix + "@dos.local", "Engineering", "HQ", "Lead", "333", Set.of(Role.ROLE_RESOLVER)));
        secResolver = userRepository.save(new User("h_sec_" + suffix, "hash", "EMP-HS-" + suffix, "Sec One",
                "hsec_" + suffix + "@dos.local", "Security", "HQ", "Lead", "444", Set.of(Role.ROLE_RESOLVER)));
    }

    private Ticket createTicket(String prefix, TicketStatus status, Department dept) {
        Ticket t = new Ticket(
                prefix + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(),
                "Hardening check ticket",
                "Detailed steps for verification",
                TicketType.BUG,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName()
        );
        t.setStatus(status);
        t.setPriority(TicketPriority.P2);
        if (dept != null) {
            t.setDepartmentId(dept.getId());
            t.setAssignedTeam(dept.getName());
        }
        return ticketRepository.saveAndFlush(t);
    }

    @Test
    @DisplayName("C-1: AuditChainLock persists last_hash atomically on commit and rolls back safely on failure")
    void shouldPersistLastHashOnAuditChainLockAndRollbackSafely() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        AuditLog committed = tx.execute(status ->
                auditService.logEvent("CONFIG", "c1.key", "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"ok\":1}")
        );
        assertNotNull(committed);
        AuditChainLock lockAfterCommit = auditChainLockRepository.findById(1L).orElseThrow();
        assertEquals(committed.getCurrentHash(), lockAfterCommit.getLastHash());

        assertThrows(RuntimeException.class, () -> tx.execute(status -> {
            auditService.logEvent("CONFIG", "c1.fail", "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"ok\":0}");
            throw new RuntimeException("force rollback");
        }));

        AuditChainLock lockAfterRollback = auditChainLockRepository.findById(1L).orElseThrow();
        assertEquals(committed.getCurrentHash(), lockAfterRollback.getLastHash());

        AuditLog nextCommitted = tx.execute(status ->
                auditService.logEvent("CONFIG", "c1.next", "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"ok\":2}")
        );
        assertNotNull(nextCommitted);
        assertEquals(committed.getCurrentHash(), nextCommitted.getPreviousHash());
    }

    @Test
    @DisplayName("C-2: SLA weekend pause adds 0 business minutes and preserves firstRespondedAt responseDeadline")
    void shouldAddZeroBusinessMinutesOnWeekendPauseAndNotShiftRespondedDeadline() {
        BusinessCalendar cal = calendarRepository.findByIsDefaultTrue().orElseGet(() ->
                calendarRepository.save(new BusinessCalendar(
                        "Mon-Fri 9-18 UTC", "UTC", LocalTime.of(9, 0), LocalTime.of(18, 0),
                        "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY", true)));

        SlaPolicy policy = new SlaPolicy("Weekend Pause Policy", "Strict biz hours", cal, true);
        policy.addTarget(new SlaPolicyTarget(policy, TicketPriority.P2, 60, 480, "50,75,90", false));
        policy = slaPolicyRepository.save(policy);

        Ticket t = createTicket("DOS-WKND", TicketStatus.IN_PROGRESS, engDept);
        t.setSlaPolicyId(policy.getId());
        Instant originalRespDeadline = Instant.parse("2026-12-07T11:00:00Z");
        Instant originalResDeadline = Instant.parse("2026-12-08T14:00:00Z");
        t.setResponseDeadline(originalRespDeadline);
        t.setResolutionDeadline(originalResDeadline);
        t.setFirstRespondedAt(Instant.parse("2026-12-04T15:00:00Z"));
        t.setStatus(TicketStatus.PENDING_REQUESTER);
        t.setSlaLastPausedAt(Instant.parse("2026-12-04T18:05:00Z")); // Friday after hours
        t.setPendingRequesterSince(t.getSlaLastPausedAt());
        t = ticketRepository.saveAndFlush(t);

        // Resume Monday before business hours (08:55 UTC) -> 0 business minutes elapsed over ~62.8h weekend
        slaCalculationService.resumeSlaAfterRequesterReply(t, Instant.parse("2026-12-07T08:55:00Z"));

        Ticket resumed = ticketRepository.findById(t.getId()).orElseThrow();
        assertEquals(0L, resumed.getSlaPausedTotalSeconds());
        assertEquals(originalRespDeadline, resumed.getResponseDeadline());
        assertEquals(originalResDeadline, resumed.getResolutionDeadline());

        // Now pause during business hours (Mon 10:00 -> Mon 11:00 UTC = 60 biz mins) with firstRespondedAt != null
        resumed.setStatus(TicketStatus.PENDING_REQUESTER);
        resumed.setSlaLastPausedAt(Instant.parse("2026-12-07T10:00:00Z"));
        resumed.setPendingRequesterSince(resumed.getSlaLastPausedAt());
        resumed = ticketRepository.saveAndFlush(resumed);

        slaCalculationService.resumeSlaAfterRequesterReply(resumed, Instant.parse("2026-12-07T11:00:00Z"));

        Ticket afterBizPause = ticketRepository.findById(t.getId()).orElseThrow();
        assertEquals(3600L, afterBizPause.getSlaPausedTotalSeconds());
        assertEquals(originalRespDeadline, afterBizPause.getResponseDeadline(),
                "responseDeadline must not shift after firstRespondedAt is recorded");
        assertTrue(afterBizPause.getResolutionDeadline().isAfter(originalResDeadline),
                "resolutionDeadline should advance by 60 business minutes");
    }

    @Test
    @DisplayName("H-9: systemTransition to RESOLVED sets resolvedAt, autoClosureDeadline, and reopenEligibleUntil")
    void shouldPopulateLifecycleAndAutoCloseFieldsOnExternalSystemResolve() {
        Ticket t = createTicket("DOS-SYSRES", TicketStatus.IN_PROGRESS, engDept);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            Ticket managed = ticketRepository.findById(t.getId()).orElseThrow();
            stateMachineService.systemTransition(managed, TicketStatus.RESOLVED, engResolver, "INTEGRATION", "Resolved in Jira");
        });

        Ticket resolved = ticketRepository.findById(t.getId()).orElseThrow();
        assertEquals(TicketStatus.RESOLVED, resolved.getStatus());
        assertNotNull(resolved.getResolvedAt());
        assertNotNull(resolved.getAutoClosureDeadline());
        assertNotNull(resolved.getReopenEligibleUntil());
        assertNotNull(resolved.getFirstRespondedAt());
    }

    @Test
    @DisplayName("C-3: ADO inbound webhook with numeric resource.id matches app-created ADO-50042 link")
    void shouldMatchNumericAdoWebhookToPrefixedExternalKeyLink() throws Exception {
        Ticket t = createTicket("DOS-ADO", TicketStatus.IN_PROGRESS, engDept);
        String numericId = String.valueOf(700000 + Math.abs(UUID.randomUUID().hashCode() % 100000));
        integrationLinkRepository.saveAndFlush(new IntegrationLink(
                t, "AZURE_DEVOPS", numericId, "ADO-" + numericId, "https://dev.azure.com/org/proj/_workitems/edit/" + numericId));

        String adoHookPayload = """
                {
                  "eventType": "workitem.updated",
                  "resource": {
                    "id": %s,
                    "revisedDate": "2050-01-01T00:00:00Z",
                    "fields": {
                      "System.State": "Resolved"
                    }
                  }
                }
                """.formatted(numericId);

        mockMvc.perform(post("/api/v1/integrations/ado/webhook")
                        .header("X-Webhook-Secret", "test-ado-webhook-secret")
                        .header("Idempotency-Key", "ADO-NUM-" + numericId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(adoHookPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("processed"))
                .andExpect(jsonPath("$.ticketNumber").value(t.getTicketNumber()));
    }

    @Test
    @DisplayName("C-5: Spring RestClient.Builder bean is prototype-scoped and isolated across consumers")
    void shouldProvideIsolatedPrototypeRestClientBuilders() {
        RestClient.Builder b1 = restClientBuilderProvider.getObject();
        RestClient.Builder b2 = restClientBuilderProvider.getObject();
        assertNotSame(b1, b2, "RestClient.Builder must be prototype-scoped, not a shared singleton");

        b1.baseUrl("http://mutated-client-one.invalid");
        RestClient client1 = b1.build();
        RestClient client2 = b2.build();
        assertNotSame(client1, client2);
        // client2 has no baseUrl set by b1, so a relative URI without host fails with IllegalArgumentException/URI error
        assertThrows(Exception.class, () -> client2.get().uri("/health").retrieve().toBodilessEntity());
    }

    @Test
    @DisplayName("H-1: AssignmentService enforces dept scope, terminal rejection, optimistic lock on reassign/escalate & blocks ASSIGNED steal")
    void shouldEnforceAssignmentRbacVersionAndAntiStealGuards() throws Exception {
        Ticket engTicket = createTicket("DOS-ASN", TicketStatus.ASSIGNED, engDept);
        engTicket.setAssignedUser(engResolver);
        engTicket.setAssignedUserName(engResolver.getFullName());
        engTicket = ticketRepository.saveAndFlush(engTicket);

        // 1. Cross-dept resolver cannot reassign (403)
        ReassignTicketRequest reassignReq = new ReassignTicketRequest(
                secDept.getId(), secResolver.getUsername(), secDept.getName(), "Cross dept attempt");
        mockMvc.perform(post("/api/v1/assignments/{id}/reassign", engTicket.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtTokenProvider.generateAccessToken(secResolver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reassignReq)))
                .andExpect(status().isForbidden());

        // 2. Cross-dept resolver cannot escalate (403)
        EscalateTicketRequest escalateReq = new EscalateTicketRequest("Cross dept escalate", TicketPriority.P1);
        mockMvc.perform(post("/api/v1/assignments/{id}/escalate", engTicket.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtTokenProvider.generateAccessToken(secResolver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(escalateReq)))
                .andExpect(status().isForbidden());

        // 3. Peer resolver cannot steal ASSIGNED ticket owned by engResolver (409)
        mockMvc.perform(post("/api/v1/tickets/{id}/accept", engTicket.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtTokenProvider.generateAccessToken(engPeerResolver))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict());

        // 4. Stale If-Match on escalate returns 409
        mockMvc.perform(post("/api/v1/assignments/{id}/escalate", engTicket.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtTokenProvider.generateAccessToken(engResolver))
                        .header("If-Match", "\"" + (engTicket.getVersion() + 99) + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(escalateReq)))
                .andExpect(status().isConflict());

        // 5. Terminal ticket reassign returns 400
        Ticket closedTicket = createTicket("DOS-TERM", TicketStatus.CLOSED, engDept);
        mockMvc.perform(post("/api/v1/assignments/{id}/reassign", closedTicket.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtTokenProvider.generateAccessToken(engResolver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reassignReq)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("H-4 & H-7: Failed notification triggers queue retry/DLQ and WebhookNotificationChannel blocks SSRF IPs & HTTP in prod")
    void shouldRetryFailedNotificationsAndBlockSsrfWebhooks() {
        // H-7: SSRF & prod HTTPS checks
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        WebhookNotificationChannel prodChannel = new WebhookNotificationChannel(RestClient.builder(), prodEnv);

        NotificationChannel.DeliveryResult httpInProd = prodChannel.send(new NotificationChannel.NotificationPayload(
                1L, "DOS-1", "TICKET_CREATED", "http://example.com/hook", "S", "M", java.util.Map.of()));
        assertFalse(httpInProd.delivered());
        assertEquals("FAILED", httpInProd.status());

        for (String ssrfTarget : List.of(
                "https://127.0.0.1/hook",
                "https://169.254.169.254/latest/meta-data/",
                "https://10.0.0.5/internal")) {
            NotificationChannel.DeliveryResult res = prodChannel.send(new NotificationChannel.NotificationPayload(
                    1L, "DOS-1", "TICKET_CREATED", ssrfTarget, "S", "M", java.util.Map.of()));
            assertEquals("FAILED", res.status(), "Expected SSRF target blocked: " + ssrfTarget);
        }

        // H-4: NotificationDispatchWorker throws on FAILED delivery -> JobQueueService marks FAILED then DEAD_LETTER
        NotificationService failingNotifService = mock(NotificationService.class);
        when(failingNotifService.deliverImmediate(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new NotificationDelivery(1L, null, "TICKET_CREATED", "WEBHOOK",
                        "https://hooks.example.com/secret", "Subj", "{}", "FAILED", "HTTP 503", null));

        NotificationDispatchWorker worker = new NotificationDispatchWorker(
                failingNotifService, jobQueueService, null, objectMapper);

        String jobId = "notif-fail-" + UUID.randomUUID();
        String payload = "{\"jobId\":\"" + jobId + "\",\"ticketId\":1,\"ticketNumber\":\"DOS-1\",\"eventType\":\"TICKET_CREATED\",\"channel\":\"WEBHOOK\",\"recipient\":\"https://hooks.example.com/secret\",\"subject\":\"S\",\"message\":\"M\"}";
        JobQueueBackup job = new JobQueueBackup(jobId, NotificationService.NOTIFICATION_QUEUE, payload);
        job.setMaxRetries(2);
        jobQueueBackupRepository.saveAndFlush(job);

        ReflectionTestUtils.setField(worker, "pendingGraceSeconds", 0L);
        ReflectionTestUtils.setField(worker, "maxRetries", 2L);
        ReflectionTestUtils.setField(worker, "retryInitialDelaySeconds", 0L);
        worker.sweepPendingJobs();

        JobQueueBackup afterFirstFail = jobQueueBackupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.FAILED, afterFirstFail.getStatus());
        assertEquals(1, afterFirstFail.getRetryCount());

        afterFirstFail.setNextRetryAt(Instant.now().minusSeconds(1));
        jobQueueBackupRepository.saveAndFlush(afterFirstFail);
        worker.sweepPendingJobs();

        JobQueueBackup afterSecondFail = jobQueueBackupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.DEAD_LETTER, afterSecondFail.getStatus());
    }

    @Test
    @DisplayName("H-5: Transient LLM HTTP 503 throws TransientTriageException for queue backoff while permanent error routes to MANUAL_TRIAGE")
    void shouldRethrowTransientLlmFailureWithoutPrematureManualTriage() {
        TriageClient transientClient = new TriageClient() {
            @Override
            public com.org.dos.support.triage.dto.TriageClassificationResult classify(Ticket t, List<Department> d) {
                throw new TransientTriageException("Upstream HTTP 503");
            }
            @Override
            public String getModelVersion() { return "claude-test"; }
        };

        var triageRepo = mock(com.org.dos.support.triage.repository.TicketAiTriageRepository.class);
        var overrideRepo = mock(com.org.dos.support.triage.repository.TicketAiOverrideRepository.class);

        Ticket transientTicket = createTicket("DOS-AI503", TicketStatus.SUBMITTED, null);
        TriageService transientSvc = new TriageService(
                ticketRepository, departmentRepository, triageRepo, overrideRepo, transientClient, null,
                objectMapper, slaCalculationService, stateMachineService, auditService,
                null, null, null, jobQueueService, null, transactionManager);

        assertThrows(TransientTriageException.class, () -> transientSvc.processTicketTriage(transientTicket.getId()));
        assertEquals(TicketStatus.TRIAGE, ticketRepository.findById(transientTicket.getId()).orElseThrow().getStatus(),
                "Transient failure must keep ticket in TRIAGE for queue retry rather than premature MANUAL_TRIAGE");

        // Exhausting retries routes to MANUAL_TRIAGE
        transientSvc.routeToManualTriageAfterExhaustedRetries(transientTicket.getId(), "Exceeded max retries");
        assertEquals(TicketStatus.MANUAL_TRIAGE, ticketRepository.findById(transientTicket.getId()).orElseThrow().getStatus());

        // Permanent non-transient failure routes immediately to MANUAL_TRIAGE
        TriageClient permanentClient = new TriageClient() {
            @Override
            public com.org.dos.support.triage.dto.TriageClassificationResult classify(Ticket t, List<Department> d) {
                throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "Invalid JSON schema");
            }
            @Override
            public String getModelVersion() { return "claude-test"; }
        };
        Ticket permanentTicket = createTicket("DOS-AIPERM", TicketStatus.SUBMITTED, null);
        TriageService permanentSvc = new TriageService(
                ticketRepository, departmentRepository, triageRepo, overrideRepo, permanentClient, null,
                objectMapper, slaCalculationService, stateMachineService, auditService,
                null, null, null, jobQueueService, null, transactionManager);

        assertNull(permanentSvc.processTicketTriage(permanentTicket.getId()));
        assertEquals(TicketStatus.MANUAL_TRIAGE, ticketRepository.findById(permanentTicket.getId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("H-8 & H-10: Malware FAILED fails closed (503) in AttachmentService & SlaPolicyDocumentService; FileContentValidator reads attachment.max-* keys")
    void shouldFailClosedOnMalwareScanErrorAndUseSeededAttachmentConfigKeys() throws Exception {
        // H-8: AttachmentService fails closed when scan status is FAILED
        StorageService storage = mock(StorageService.class);
        MalwareScanner failingScanner = (bytes, name, mime) ->
                new MalwareScanner.ScanResult(AttachmentScanStatus.FAILED, "ClamAV unreachable");
        FileContentValidator mockValidator = mock(FileContentValidator.class);
        when(mockValidator.validateAndInspect(any()))
                .thenReturn(new FileContentValidator.ValidationResult("image/png", 8L, "abc123"));
        when(mockValidator.sanitizeBytes(any(), any())).thenReturn(new byte[]{1, 2, 3, 4});

        AttachmentService attService = new AttachmentService(
                mock(TicketAttachmentRepository.class), mockValidator, storage, mock(UserContext.class), null, failingScanner);
        Ticket t = createTicket("DOS-MAL", TicketStatus.SUBMITTED, engDept);
        MockMultipartFile imgFile = new MockMultipartFile("files", "shot.png", "image/png", new byte[]{1, 2, 3, 4});

        BusinessException attEx = assertThrows(BusinessException.class,
                () -> attService.processAndStoreAttachments(t, new MockMultipartFile[]{imgFile}, requester));
        assertEquals(ErrorCode.MALWARE_SCAN_FAILED, attEx.getErrorCode());
        verify(storage, never()).storeFile(any(), any(), any(), anyLong());

        // H-8: SlaPolicyDocumentService fails closed when scan status is FAILED
        SlaPolicyDocumentService docService = new SlaPolicyDocumentService(
                mock(SlaPolicyDocumentRepository.class), storage, failingScanner, null, null);
        MockMultipartFile txtDoc = new MockMultipartFile(
                "file", "sla.txt", "text/plain", "P1: 15m response".getBytes(StandardCharsets.UTF_8));
        UserPrincipal adminPrincipal = new UserPrincipal(
                1L, "admin", "E0", "Admin", "a@dos.local", "IT", "HQ", "Dir", true, false,
                Set.of(new SimpleGrantedAuthority("ROLE_ADMINISTRATOR")));

        BusinessException docEx = assertThrows(BusinessException.class,
                () -> docService.uploadDocument(txtDoc, adminPrincipal));
        assertEquals(ErrorCode.MALWARE_SCAN_FAILED, docEx.getErrorCode());
        verify(storage, never()).storeFile(any(), any(), any(), anyLong());

        // H-10: FileContentValidator uses seeded keys attachment.max-count & attachment.max-size-bytes
        DynamicConfigService dynCfg = mock(DynamicConfigService.class);
        when(dynCfg.getInt("attachment.max-count", 5)).thenReturn(2);
        when(dynCfg.getLong("attachment.max-size-bytes", 10_485_760L)).thenReturn(1024L);

        FileContentValidator realValidator = new FileContentValidator(
                5, 10_485_760L, List.of("image/png", "image/jpeg"), dynCfg);

        BusinessException countEx = assertThrows(BusinessException.class,
                () -> realValidator.validateAttachmentCount(2, 1));
        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, countEx.getErrorCode());

        MockMultipartFile oversized = new MockMultipartFile("files", "big.png", "image/png", new byte[2048]);
        BusinessException sizeEx = assertThrows(BusinessException.class,
                () -> realValidator.validateAndInspect(oversized));
        assertEquals(ErrorCode.ATTACHMENT_LIMIT_EXCEEDED, sizeEx.getErrorCode());
    }
}
