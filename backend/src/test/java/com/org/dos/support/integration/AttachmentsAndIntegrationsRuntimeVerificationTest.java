package com.org.dos.support.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.attachment.model.AttachmentScanStatus;
import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.integration.ado.dto.AdoWorkItemResponse;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
import com.org.dos.support.integration.ado.service.AdoService;
import com.org.dos.support.integration.assignment.dto.AssignmentCallbackRequest;
import com.org.dos.support.integration.assignment.security.AssignmentWebhookSecurityService;
import com.org.dos.support.integration.git.client.DefaultGitIntegrationClient;
import com.org.dos.support.integration.git.client.GitIntegrationClient;
import com.org.dos.support.integration.git.dto.GitCommitDto;
import com.org.dos.support.integration.git.dto.GitPullRequestDto;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.jira.service.JiraService;
import com.org.dos.support.integration.model.FailedIntegration;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.integration.retry.dto.FailedIntegrationResponse;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.dto.TicketSubmitRequest;
import com.org.dos.support.ticket.model.Ticket;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end runtime verification suite for Batch 5F.3:
 * Attachments, Jira, Azure DevOps, Git Phase 2 stub, Webhook Security, and Retry Handling.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@org.springframework.transaction.annotation.Transactional
public class AttachmentsAndIntegrationsRuntimeVerificationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TicketAttachmentRepository attachmentRepository;

    @Autowired
    private IntegrationLinkRepository linkRepository;

    @Autowired
    private FailedIntegrationRepository failedRepository;

    @Autowired
    private TicketAssignmentHistoryRepository assignmentHistoryRepository;

    @Autowired
    private ProcessedWebhookEventRepository webhookEventRepository;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JiraService jiraService;

    @Autowired
    private AdoService adoService;

    @Autowired
    private IntegrationRetryService retryService;

    @Autowired
    private AssignmentWebhookSecurityService webhookSecurityService;

    @Autowired
    private GitIntegrationClient gitClient;

    private User requesterAlice;
    private User requesterBob;
    private User supportAgent;
    private User resolverUser;
    private User adminUser;

    private String aliceToken;
    private String bobToken;
    private String agentToken;
    private String adminToken;

    private static final byte[] VALID_PNG_BYTES = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D
    };

    @BeforeEach
    void setUp() {
        failedRepository.deleteAll();
        linkRepository.deleteAll();
        assignmentHistoryRepository.deleteAll();
        webhookEventRepository.deleteAll();
        attachmentRepository.deleteAll();
        ticketRepository.deleteAll();
        refreshTokenRepository.deleteAll();

        requesterAlice = getOrCreateUser("attach_alice", "ROLE_REQUESTER", "EMP-ALICE");
        requesterBob = getOrCreateUser("attach_bob", "ROLE_REQUESTER", "EMP-BOB");
        supportAgent = getOrCreateUser("attach_agent", "ROLE_SUPPORT_AGENT", "EMP-AGENT");
        resolverUser = getOrCreateUser("attach_resolver", "ROLE_RESOLVER", "EMP-RESOLVER");
        adminUser = getOrCreateUser("attach_admin", "ROLE_ADMINISTRATOR", "EMP-ADMIN");

        aliceToken = "Bearer " + jwtTokenProvider.generateAccessToken(requesterAlice);
        bobToken = "Bearer " + jwtTokenProvider.generateAccessToken(requesterBob);
        agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(supportAgent);
        adminToken = "Bearer " + jwtTokenProvider.generateAccessToken(adminUser);
    }

    private User getOrCreateUser(String username, String roleName, String empId) {
        return userRepository.findByUsername(username).orElseGet(() -> {
            User u = new User(
                    username,
                    passwordEncoder.encode("Password@123"),
                    empId,
                    username.toUpperCase() + " User",
                    username + "@dos.local",
                    "Engineering",
                    "HQ",
                    "Lead",
                    "555-1234",
                    Set.of(Role.valueOf(roleName))
            );
            return userRepository.save(u);
        });
    }

    // ==========================================
    // PART 1: ATTACHMENT UPLOAD & DOWNLOAD
    // ==========================================

    @Test
    @DisplayName("Part 1: Multipart submission persists attachment metadata and allows authorized download")
    void testMultipartAttachmentUploadAndAuthorizedDownload() throws Exception {
        TicketSubmitRequest submitReq = new TicketSubmitRequest(
                "Billing UI Error",
                "Screenshot attached showing error dialog",
                TicketType.BUG,
                "Finance",
                "Billing App"
        );

        MockMultipartFile ticketPart = new MockMultipartFile(
                "ticket", "", "application/json", objectMapper.writeValueAsBytes(submitReq)
        );
        MockMultipartFile filePart = new MockMultipartFile(
                "files", "error_dialog.png", "image/png", VALID_PNG_BYTES
        );

        MvcResult result = mockMvc.perform(multipart("/api/v1/tickets")
                        .file(ticketPart)
                        .file(filePart)
                        .header("Authorization", aliceToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ticketNumber").isString())
                .andExpect(jsonPath("$.attachments", hasSize(1)))
                .andExpect(jsonPath("$.attachments[0].fileName", is("error_dialog.png")))
                .andExpect(jsonPath("$.attachments[0].contentType", is("image/png")))
                .andExpect(jsonPath("$.attachments[0].fileSizeBytes", is(VALID_PNG_BYTES.length)))
                .andExpect(jsonPath("$.attachments[0].scanStatus", is("CLEAN")))
                .andExpect(jsonPath("$.attachments[0].sha256Checksum").isString())
                .andReturn();

        String responseBody = result.getResponse().getContentAsString();
        Long attachmentId = objectMapper.readTree(responseBody).get("attachments").get(0).get("id").asLong();
        String downloadUrl = objectMapper.readTree(responseBody).get("attachments").get(0).get("downloadUrl").asText();

        // 1. Authorized Download by Owner (Alice)
        byte[] downloadedBytes = mockMvc.perform(get("/api/v1/attachments/" + attachmentId + "/download")
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("Content-Disposition", containsString("error_dialog.png")))
                .andReturn().getResponse().getContentAsByteArray();

        assertArrayEquals(VALID_PNG_BYTES, downloadedBytes);

        // 2. Authorized Download by Support Agent
        mockMvc.perform(get("/api/v1/attachments/" + attachmentId + "/download")
                        .header("Authorization", agentToken))
                .andExpect(status().isOk());

        // 3. Authorized Download by Administrator
        mockMvc.perform(get("/api/v1/attachments/" + attachmentId + "/download")
                        .header("Authorization", adminToken))
                .andExpect(status().isOk());

        // 4. Download by storage key URL
        mockMvc.perform(get(downloadUrl)
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"));
    }

    @Test
    @DisplayName("Part 1: IDOR Defense - Requester cannot download another user's attachment")
    void testUnauthorizedUserCannotDownloadAttachment() throws Exception {
        Ticket ticket = ticketRepository.save(new Ticket(
                "DOS-20261105-0010", "Alice Private Ticket", "Private Desc",
                TicketType.INCIDENT, requesterAlice, "EMP-ALICE", "Alice User",
                "alice@dos.local", "Eng", "HQ", "Lead"
        ));

        TicketAttachment attachment = attachmentRepository.save(new TicketAttachment(
                ticket, "private_notes.png", "tickets/DOS-20261105-0010/uuid_notes.png",
                "image/png", (long) VALID_PNG_BYTES.length, "dummy-hash",
                AttachmentScanStatus.CLEAN, requesterAlice
        ));

        // Bob attempts to download Alice's attachment
        mockMvc.perform(get("/api/v1/attachments/" + attachment.getId() + "/download")
                        .header("Authorization", bobToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));
    }

    @Test
    @DisplayName("Part 1: Missing attachment returns 404 ATTACHMENT_NOT_FOUND")
    void testMissingAttachmentReturns404() throws Exception {
        mockMvc.perform(get("/api/v1/attachments/999999/download")
                        .header("Authorization", aliceToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode", is("ATTACHMENT_NOT_FOUND")));
    }

    @Test
    @DisplayName("Part 1: Disguised text file is rejected via magic-byte inspection")
    void testDisguisedExecutableOrTextFileRejected() throws Exception {
        TicketSubmitRequest submitReq = new TicketSubmitRequest(
                "Malicious upload", "Attaching fake png", TicketType.BUG, "IT", "App"
        );
        MockMultipartFile ticketPart = new MockMultipartFile(
                "ticket", "", "application/json", objectMapper.writeValueAsBytes(submitReq)
        );
        MockMultipartFile fakePng = new MockMultipartFile(
                "files", "fake.png", "image/png", "This is plain text masked as png".getBytes(StandardCharsets.UTF_8)
        );

        mockMvc.perform(multipart("/api/v1/tickets")
                        .file(ticketPart)
                        .file(fakePng)
                        .header("Authorization", aliceToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("INVALID_FILE_TYPE")));
    }

    // ==========================================
    // PART 2: JIRA INTEGRATION (MOCK MODE)
    // ==========================================

    @Test
    @DisplayName("Part 2: Jira issue creation in mock mode persists IntegrationLink and handles idempotency")
    void testJiraMockIntegrationAndIdempotency() {
        Ticket ticket = ticketRepository.save(new Ticket(
                "DOS-20261105-0020", "Network outage", "Core switch down",
                TicketType.INCIDENT, requesterAlice, "EMP-ALICE", "Alice User",
                "alice@dos.local", "Eng", "HQ", "Lead"
        ));

        CreateJiraIssueRequest req = new CreateJiraIssueRequest("DOS", "Bug", "Network outage issue in Jira");
        JiraIssueResponse response1 = jiraService.createOrLinkIssue(ticket.getId(), req, supportAgent);

        assertNotNull(response1);
        assertEquals("DOS-101", response1.externalKey());
        assertEquals("SYNCHRONIZED", response1.syncStatus());

        // Verify IntegrationLink persisted in repository
        List<IntegrationLink> links = linkRepository.findByTicketId(ticket.getId());
        assertEquals(1, links.size());
        assertEquals("JIRA", links.get(0).getSystemType());
        assertEquals("DOS-101", links.get(0).getExternalKey());

        // Idempotent secondary call returns existing link without duplicate creation
        JiraIssueResponse response2 = jiraService.createOrLinkIssue(ticket.getId(), req, supportAgent);
        assertEquals("DOS-101", response2.externalKey());
        assertEquals(1, linkRepository.findByTicketId(ticket.getId()).size());
    }

    // ==========================================
    // PART 3: AZURE DEVOPS INTEGRATION (MOCK MODE)
    // ==========================================

    @Test
    @DisplayName("Part 3: Azure DevOps work item creation in mock mode persists IntegrationLink")
    void testAdoMockIntegrationAndIdempotency() {
        Ticket ticket = ticketRepository.save(new Ticket(
                "DOS-20261105-0030", "Payment gateway defect", "Timeout on checkout",
                TicketType.BUG, requesterAlice, "EMP-ALICE", "Alice User",
                "alice@dos.local", "Eng", "HQ", "Lead"
        ));

        CreateAdoWorkItemRequest req = new CreateAdoWorkItemRequest("DOS-Project", "Bug", "Payment gateway defect in ADO");
        AdoWorkItemResponse response1 = adoService.createOrLinkWorkItem(ticket.getId(), req, supportAgent);

        assertNotNull(response1);
        assertEquals("ADO-50042", response1.externalKey());
        assertEquals("SYNCHRONIZED", response1.syncStatus());

        // Verify IntegrationLink persisted
        List<IntegrationLink> links = linkRepository.findByTicketId(ticket.getId());
        assertEquals(1, links.size());
        assertEquals("AZURE_DEVOPS", links.get(0).getSystemType());
        assertEquals("ADO-50042", links.get(0).getExternalKey());

        // Idempotent second call
        AdoWorkItemResponse response2 = adoService.createOrLinkWorkItem(ticket.getId(), req, supportAgent);
        assertEquals("ADO-50042", response2.externalKey());
        assertEquals(1, linkRepository.findByTicketId(ticket.getId()).size());
    }

    // ==========================================
    // PART 4: GITHUB / GIT INTEGRATION PHASE 2 STUB
    // ==========================================

    @Test
    @DisplayName("Part 4: Git integration client is verified as Phase 2 stub (FR-24)")
    void testGitIntegrationClientPhase2StubStatus() {
        assertNotNull(gitClient, "GitIntegrationClient must be injected as a managed Spring bean");
        assertTrue(gitClient instanceof DefaultGitIntegrationClient, "Bean should be DefaultGitIntegrationClient Phase 2 stub");

        String ticketNumber = "DOS-20261105-0040";
        List<GitCommitDto> commits = gitClient.getAssociatedCommits(ticketNumber);
        assertNotNull(commits);
        assertFalse(commits.isEmpty());
        assertEquals("a1b2c3d4", commits.get(0).commitHash());
        assertTrue(commits.get(0).message().contains(ticketNumber));

        List<GitPullRequestDto> pullRequests = gitClient.getAssociatedPullRequests(ticketNumber);
        assertNotNull(pullRequests);
        assertFalse(pullRequests.isEmpty());
        assertEquals(42, pullRequests.get(0).prNumber());
        assertEquals("MERGED", pullRequests.get(0).status());
    }

    // ==========================================
    // PART 5: WEBHOOK HMAC-SHA256 SECURITY & IDEMPOTENCY
    // ==========================================

    @Test
    @DisplayName("Part 5: Inbound assignment webhook validates HMAC-SHA256 signature and updates ticket")
    void testValidWebhookWithSignatureAndFreshTimestamp() throws Exception {
        Ticket ticket = ticketRepository.save(new Ticket(
                "DOS-20261105-0050", "Assignment Webhook Test", "Testing webhook",
                TicketType.INCIDENT, requesterAlice, "EMP-ALICE", "Alice User",
                "alice@dos.local", "Eng", "HQ", "Lead"
        ));
        ticket.setStatus(TicketStatus.CLASSIFIED);
        ticketRepository.save(ticket);

        AssignmentCallbackRequest callback = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "IT Support",
                "attach_agent",
                "Assigned via external scheduler",
                Instant.now()
        );
        String body = objectMapper.writeValueAsString(callback);
        String timestamp = String.valueOf(Instant.now().toEpochMilli());
        String signature = webhookSecurityService.computeHmacSha256(timestamp, body);

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", timestamp)
                        .header("Idempotency-Key", "IDEMP-0050-1")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACKNOWLEDGED")))
                .andExpect(jsonPath("$.ticketNumber", is(ticket.getTicketNumber())));

        Ticket updatedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNED, updatedTicket.getStatus());
        assertEquals(supportAgent.getFullName(), updatedTicket.getAssignedUserName());
        assertEquals("IT Support", updatedTicket.getAssignedTeam());
    }

    @Test
    @DisplayName("Part 5: Inbound webhook with corrupted signature is rejected (401 INVALID_SIGNATURE)")
    void testCorruptedSignatureWebhookIsRejected() throws Exception {
        String body = "{\"ticketNumber\":\"DOS-20261105-0050\"}";
        String timestamp = String.valueOf(Instant.now().toEpochMilli());

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "corrupted-signature-hex-1234")
                        .header("X-Timestamp", timestamp)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("INVALID_SIGNATURE")));
    }

    @Test
    @DisplayName("Part 5: Inbound webhook with expired timestamp is rejected (401 WEBHOOK_REPLAY_DETECTED)")
    void testExpiredTimestampWebhookIsRejected() throws Exception {
        String body = "{\"ticketNumber\":\"DOS-20261105-0050\"}";
        // 600 seconds in the past (> 300s tolerance)
        String expiredTimestamp = String.valueOf(Instant.now().minusSeconds(600).toEpochMilli());
        String signature = webhookSecurityService.computeHmacSha256(expiredTimestamp, body);

        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", expiredTimestamp)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode", is("WEBHOOK_REPLAY_DETECTED")));
    }

    @Test
    @DisplayName("Part 5: Duplicate webhook delivery is acknowledged idempotently without double-processing")
    void testDuplicateWebhookDeliveryIsIdempotent() throws Exception {
        Ticket ticket = ticketRepository.save(new Ticket(
                "DOS-20261105-0052", "Duplicate Webhook Ticket", "Testing duplicate delivery",
                TicketType.INCIDENT, requesterAlice, "EMP-ALICE", "Alice User",
                "alice@dos.local", "Eng", "HQ", "Lead"
        ));
        ticket.setStatus(TicketStatus.CLASSIFIED);
        ticketRepository.save(ticket);

        AssignmentCallbackRequest callback = new AssignmentCallbackRequest(
                ticket.getTicketNumber(),
                "Support Desk",
                "attach_agent",
                "Initial assignment",
                Instant.now()
        );
        String body = objectMapper.writeValueAsString(callback);
        String timestamp = String.valueOf(Instant.now().toEpochMilli());
        String signature = webhookSecurityService.computeHmacSha256(timestamp, body);
        String idempotencyKey = "IDEMP-0052-DUP";

        // First delivery -> 200 OK
        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", timestamp)
                        .header("Idempotency-Key", idempotencyKey)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACKNOWLEDGED")));

        int historyCountBefore = assignmentHistoryRepository.findByTicketIdOrderByAssignedAtDesc(ticket.getId()).size();
        assertEquals(1, historyCountBefore);

        // Duplicate delivery with identical Idempotency-Key -> 200 OK without re-inserting history
        mockMvc.perform(post("/api/v1/integrations/assignment/callback")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .header("X-Timestamp", timestamp)
                        .header("Idempotency-Key", idempotencyKey)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("ACKNOWLEDGED")));

        int historyCountAfter = assignmentHistoryRepository.findByTicketIdOrderByAssignedAtDesc(ticket.getId()).size();
        assertEquals(1, historyCountAfter, "Duplicate webhook must not create a duplicate history record");
    }

    // ==========================================
    // PART 6: RETRY & FAILURE HANDLING
    // ==========================================

    @Test
    @DisplayName("Part 6: Integration failure dead-letter recording, exponential backoff, and retry recovery")
    void testIntegrationDeadLetterAndRetryHandling() {
        Ticket ticket = ticketRepository.save(new Ticket(
                "DOS-20261105-0060", "Retry Test Ticket", "Testing dead letter retry",
                TicketType.BUG, requesterAlice, "EMP-ALICE", "Alice User",
                "alice@dos.local", "Eng", "HQ", "Lead"
        ));

        // 1. Record failure
        FailedIntegration failure = retryService.recordFailure(
                ticket,
                "JIRA",
                "CREATE",
                "{\"projectKey\":\"DOS\"}",
                "Simulated Jira connection timeout"
        );

        assertNotNull(failure.getId());
        assertFalse(failure.isResolved());
        assertEquals(1, failure.getAttemptCount());
        assertEquals(5, failure.getMaxRetries());

        // 2. Retry succeeds (using manualRetry)
        FailedIntegrationResponse retryResult = retryService.manualRetry(failure.getId(), adminUser);
        assertTrue(retryResult.isResolved());
        assertEquals(2, retryResult.attemptCount());
    }
}
