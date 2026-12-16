package com.org.dos.support.hardening;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.attachment.service.AttachmentService;
import com.org.dos.support.attachment.service.FileContentValidator;
import com.org.dos.support.attachment.service.StorageService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.LoginRateLimitFilter;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.integration.ado.api.AdoWebhookController;
import com.org.dos.support.integration.jira.api.JiraWebhookController;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import com.org.dos.support.integration.service.IntegrationConflictResolver;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Verification tests for final backend hardening items H-3, H-6, and H-11.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:finalhardeningdb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.triage.worker.db-sweep-ms=3600000"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FinalHardeningVerificationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private IntegrationLinkRepository linkRepository;
    @Autowired private ProcessedWebhookEventRepository webhookEventRepository;
    @Autowired private IntegrationConflictResolver conflictResolver;
    @Autowired private PlatformTransactionManager transactionManager;

    private User admin;
    private Ticket linkedTicket;

    @BeforeEach
    void setUp() {
        webhookEventRepository.deleteAll();
        linkRepository.deleteAll();
        ticketRepository.deleteAll();
        userRepository.deleteAll();

        admin = userRepository.save(new User(
                "admin", "hash", "EMP-H01", "Admin Hardening", "admin.hardening@dos.local",
                "IT", "HQ", "Admin", "100", Set.of(Role.ROLE_ADMINISTRATOR)));

        linkedTicket = new Ticket(
                "DOS-20261216-9001",
                "Webhook Hardening Ticket",
                "Testing webhook deduplication and signatures",
                TicketType.BUG,
                admin,
                admin.getEmployeeId(),
                admin.getFullName(),
                admin.getEmail(),
                admin.getDepartment(),
                admin.getLocation(),
                admin.getManagerName()
        );
        linkedTicket.setStatus(TicketStatus.IN_PROGRESS);
        linkedTicket = ticketRepository.save(linkedTicket);

        linkRepository.save(new IntegrationLink(
                linkedTicket, "JIRA", "10901", "DOS-9001", "https://jira.local/browse/DOS-9001"));
        linkRepository.save(new IntegrationLink(
                linkedTicket, "AZURE_DEVOPS", "50901", "ADO-50901", "https://dev.azure.com/org/proj/_workitems/edit/50901"));
    }

    @Test
    @DisplayName("H-3: LoginRateLimitFilter rejects >4 KB login payloads with 413 without buffering full body")
    void loginRateLimitRejectsOversizedPayloadWith413() throws Exception {
        LoginRateLimitFilter filter = new LoginRateLimitFilter(null, null, objectMapper, true, 10, 5);
        FilterChain chain = mock(FilterChain.class);

        String oversized = "{\"username\":\"alice\",\"password\":\"" + "x".repeat(5000) + "\"}";
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        req.setRemoteAddr("10.1.2.3");
        req.setContentType(MediaType.APPLICATION_JSON_VALUE);
        req.setContent(oversized.getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, chain);

        assertEquals(413, res.getStatus());
        assertTrue(res.getContentAsString().contains("VALIDATION_FAILED"));
        verifyNoInteractions(chain);
    }

    @Test
    @DisplayName("H-3: LoginRateLimitFilter enforces sliding window via single atomic Redis Lua script execution")
    void loginRateLimitUsesSingleAtomicLuaScriptInRedis() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any(), any()))
                .thenReturn(1L)
                .thenReturn(1L)
                .thenReturn(0L);

        LoginRateLimitFilter filter = new LoginRateLimitFilter(redisTemplate, null, objectMapper, true, 10, 5);
        FilterChain chain = mock(FilterChain.class);

        MockHttpServletRequest allowedReq = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        allowedReq.setRemoteAddr("10.1.2.4");
        allowedReq.setContent("{\"username\":\"alice\",\"password\":\"secret\"}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse allowedRes = new MockHttpServletResponse();

        filter.doFilter(allowedReq, allowedRes, chain);
        assertEquals(200, allowedRes.getStatus());
        verify(chain, times(1)).doFilter(any(), any());
        // 1 call for IP bucket + 1 call for username bucket (2 total, never 4 commands per bucket)
        verify(redisTemplate, times(2)).execute(any(RedisScript.class), anyList(), any(), any(), any(), any(), any());

        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        blockedReq.setRemoteAddr("10.1.2.4");
        blockedReq.setContent("{\"username\":\"alice\",\"password\":\"secret\"}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();

        filter.doFilter(blockedReq, blockedRes, chain);
        assertEquals(429, blockedRes.getStatus());
        assertEquals("60", blockedRes.getHeader("Retry-After"));
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    @DisplayName("H-6: Jira & ADO webhooks deterministically deduplicate repeated deliveries without Idempotency-Key")
    void webhooksDeduplicateWithoutIdempotencyKeyHeader() throws Exception {
        String jiraPayload = "{\"issueKey\":\"DOS-9001\",\"status\":\"In Progress\",\"webhookEvent\":\"jira:issue_updated\"}";

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Webhook-Secret", "test-jira-webhook-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jiraPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("processed")));

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Webhook-Secret", "test-jira-webhook-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jiraPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("duplicate_ignored")));

        String adoPayload = "{\"workItemId\":\"50901\",\"state\":\"Active\",\"eventType\":\"workitem.updated\"}";

        mockMvc.perform(post("/api/v1/integrations/ado/webhook")
                        .header("X-Webhook-Secret", "test-ado-webhook-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(adoPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("processed")));

        mockMvc.perform(post("/api/v1/integrations/ado/webhook")
                        .header("X-Webhook-Secret", "test-ado-webhook-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(adoPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("duplicate_ignored")));
    }

    @Test
    @DisplayName("H-6: Jira webhook supports X-Hub-Signature (sha1/sha256) and rejects invalid signatures")
    void jiraWebhookSupportsXHubSignature() throws Exception {
        String payload = "{\"issueKey\":\"DOS-9001\",\"status\":\"In Progress\"}";
        String sha1Sig = "sha1=" + hmacHex("HmacSHA1", "test-jira-webhook-secret", payload);

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Hub-Signature", sha1Sig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("processed")));

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Hub-Signature", "sha1=deadbeef")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("INVALID_SIGNATURE")));
    }

    @Test
    @DisplayName("H-6: Jira & ADO webhooks reject stale/future X-Timestamp beyond +/-300s replay window")
    void webhooksRejectExpiredTimestamps() throws Exception {
        String staleEpochSeconds = String.valueOf(Instant.now().minusSeconds(600).getEpochSecond());

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Webhook-Secret", "test-jira-webhook-secret")
                        .header("X-Timestamp", staleEpochSeconds)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"issueKey\":\"DOS-9001\",\"status\":\"In Progress\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("WEBHOOK_REPLAY_DETECTED")));

        mockMvc.perform(post("/api/v1/integrations/ado/webhook")
                        .header("X-Webhook-Secret", "test-ado-webhook-secret")
                        .header("X-Timestamp", staleEpochSeconds)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workItemId\":\"50901\",\"state\":\"Active\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("WEBHOOK_REPLAY_DETECTED")));
    }

    @Test
    @DisplayName("H-6: Jira & ADO webhook controllers fail fast on startup in prod when live mode enabled and secret blank")
    void webhookControllersFailFastInProdWithBlankSecret() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("dummy", "1");
        prodEnv.setActiveProfiles("prod");

        JiraWebhookController jiraController = new JiraWebhookController(
                linkRepository, webhookEventRepository, conflictResolver, userRepository, objectMapper, "   ");
        ReflectionTestUtils.setField(jiraController, "environment", prodEnv);
        ReflectionTestUtils.setField(jiraController, "mockEnabled", false);
        assertThrows(IllegalStateException.class,
                () -> ReflectionTestUtils.invokeMethod(jiraController, "validateProductionConfiguration"));

        AdoWebhookController adoController = new AdoWebhookController(
                linkRepository, webhookEventRepository, conflictResolver, userRepository, objectMapper, "");
        ReflectionTestUtils.setField(adoController, "environment", prodEnv);
        ReflectionTestUtils.setField(adoController, "mockEnabled", false);
        assertThrows(IllegalStateException.class,
                () -> ReflectionTestUtils.invokeMethod(adoController, "validateProductionConfiguration"));
    }

    @Test
    @DisplayName("H-11: AttachmentService deletes uploaded storage keys via afterCompletion(STATUS_ROLLED_BACK) on late TX rollback")
    void attachmentServiceDeletesStorageKeysOnTransactionRollback() {
        TicketAttachmentRepository mockAttachmentRepo = mock(TicketAttachmentRepository.class);
        FileContentValidator mockValidator = mock(FileContentValidator.class);
        StorageService mockStorage = mock(StorageService.class);
        UserContext mockUserContext = mock(UserContext.class);

        AttachmentService attachmentService = new AttachmentService(
                mockAttachmentRepo, mockValidator, mockStorage, mockUserContext);

        MockMultipartFile file = new MockMultipartFile(
                "files", "late-rollback.png", "image/png", new byte[]{1, 2, 3, 4});
        when(mockValidator.validateAndInspect(any(MultipartFile.class)))
                .thenReturn(new FileContentValidator.ValidationResult("image/png", 4L, "sha256-test"));
        when(mockAttachmentRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        // Simulate a closed/unavailable JPA session during TransactionSynchronization.afterCompletion
        when(mockAttachmentRepo.findByStorageKey(anyString()))
                .thenThrow(new IllegalStateException("Session is closed during rollback"));

        List<String> uploadedKeys = new ArrayList<>();
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        assertThrows(RuntimeException.class, () -> txTemplate.execute(status -> {
            attachmentService.registerRollbackCompensation(uploadedKeys, linkedTicket.getId());
            attachmentService.processAndStoreAttachments(linkedTicket, new MultipartFile[]{file}, admin, uploadedKeys);
            // Simulate late failure after upload (e.g., audit/notification failure before commit)
            throw new RuntimeException("Late post-upload failure forcing rollback");
        }));

        verify(mockStorage, times(1)).storeFile(anyString(), any(InputStream.class), eq("image/png"), eq(4L));
        ArgumentCaptor<String> deletedKey = ArgumentCaptor.forClass(String.class);
        verify(mockStorage, times(1)).deleteFile(deletedKey.capture());
        assertTrue(deletedKey.getValue().startsWith("tickets/DOS-20261216-9001/"));
    }

    private String hmacHex(String algorithm, String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance(algorithm);
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), algorithm));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
