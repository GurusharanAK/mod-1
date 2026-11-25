package com.org.dos.support.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.ticket.dto.TicketSubmitRequest;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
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

import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end integration test for Ticket Submission, S3 Attachments, and Async Queuing.
 * Traceability: FR-01, FR-02, FR-03, FR-04, FR-27, FR-28, NFR-04, NFR-14, NFR-16
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TicketSubmissionIntegrationTest {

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
    private com.org.dos.support.triage.repository.TicketAiOverrideRepository aiOverrideRepository;

    @Autowired
    private com.org.dos.support.triage.repository.TicketAiTriageRepository triageRepository;

    @Autowired
    private com.org.dos.support.ticket.repository.TicketStatusHistoryRepository historyRepository;

    @Autowired
    private com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository assignmentHistoryRepository;

    @Autowired
    private com.org.dos.support.integration.repository.FailedIntegrationRepository failedIntegrationRepository;

    @Autowired
    private com.org.dos.support.integration.repository.IntegrationLinkRepository linkRepository;

    @Autowired
    private JobQueueBackupRepository jobQueueBackupRepository;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private User requesterUser;
    private String requesterToken;

    private static final byte[] VALID_PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D
    };

    @BeforeEach
    void setUp() {
        failedIntegrationRepository.deleteAll();
        linkRepository.deleteAll();
        assignmentHistoryRepository.deleteAll();
        attachmentRepository.deleteAll();
        aiOverrideRepository.deleteAll();
        triageRepository.deleteAll();
        historyRepository.deleteAll();
        ticketRepository.deleteAll();
        jobQueueBackupRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        requesterUser = new User(
                "john.doe",
                passwordEncoder.encode("Password@123"),
                "EMP-00123",
                "John Doe",
                "john.doe@company.com",
                "Engineering",
                "Bangalore-HQ",
                "Sarah Connor",
                "+1-555-0199",
                Set.of(Role.ROLE_REQUESTER)
        );
        userRepository.save(requesterUser);

        requesterToken = "Bearer " + jwtTokenProvider.generateAccessToken(requesterUser);
    }

    @Test
    @DisplayName("FR-01, FR-03, FR-04, FR-28, NFR-14, NFR-16: Submit text ticket via JSON returns 201 with immutable requester details and queues async job")
    void shouldSubmitTextTicketSuccessfully() throws Exception {
        TicketSubmitRequest request = new TicketSubmitRequest(
                "VPN disconnects frequently",
                "Every 10 minutes the VPN connection drops during video calls.",
                TicketType.BUG,
                "IT Infrastructure",
                "GlobalProtect VPN"
        );

        mockMvc.perform(post("/api/v1/tickets")
                        .header("Authorization", requesterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.ticketNumber", matchesPattern("^DOS-\\d{8}-\\d{4}$")))
                .andExpect(jsonPath("$.version", is(0))) // NFR-14: Optimistic locking version
                .andExpect(jsonPath("$.status", is("SUBMITTED")))
                .andExpect(jsonPath("$.title", is("VPN disconnects frequently")))
                .andExpect(jsonPath("$.submissionType", is("BUG")))
                // FR-03: Auto-associated immutable requester attributes
                .andExpect(jsonPath("$.requester.empId", is("EMP-00123")))
                .andExpect(jsonPath("$.requester.name", is("John Doe")))
                .andExpect(jsonPath("$.requester.email", is("john.doe@company.com")))
                .andExpect(jsonPath("$.requester.department", is("Engineering")))
                .andExpect(jsonPath("$.requester.location", is("Bangalore-HQ")))
                .andExpect(jsonPath("$.requester.manager", is("Sarah Connor")))
                .andExpect(jsonPath("$.attachments", hasSize(0)));

        // NFR-16: Verify dual-write async backup entry in MySQL for triage queue
        List<JobQueueBackup> backupJobs = jobQueueBackupRepository.findAll().stream()
                .filter(j -> "queue:ticket:triage".equals(j.getQueueName()))
                .toList();
        assertEquals(1, backupJobs.size());
        JobQueueBackup backup = backupJobs.get(0);
        assertEquals("queue:ticket:triage", backup.getQueueName());
        assertEquals(JobStatus.PENDING, backup.getStatus());
        assertTrue(backup.getPayloadJson().contains("VPN disconnects frequently"));
    }

    @Test
    @DisplayName("FR-02, FR-27, NFR-01: Submit ticket with visual attachment validates magic bytes and persists attachment")
    void shouldSubmitTicketWithAttachmentSuccessfully() throws Exception {
        TicketSubmitRequest ticketRequest = new TicketSubmitRequest(
                "UI rendering defect on checkout page",
                "The checkout button overlaps with the shipping address card.",
                TicketType.BUG,
                "Frontend",
                "Web Portal"
        );

        MockMultipartFile ticketPart = new MockMultipartFile(
                "ticket",
                "",
                "application/json",
                objectMapper.writeValueAsBytes(ticketRequest)
        );

        MockMultipartFile filePart = new MockMultipartFile(
                "files",
                "screenshot.png",
                "image/png",
                VALID_PNG
        );

        mockMvc.perform(multipart("/api/v1/tickets")
                        .file(ticketPart)
                        .file(filePart)
                        .header("Authorization", requesterToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ticketNumber", matchesPattern("^DOS-\\d{8}-\\d{4}$")))
                .andExpect(jsonPath("$.attachments", hasSize(1)))
                .andExpect(jsonPath("$.attachments[0].fileName", is("screenshot.png")))
                .andExpect(jsonPath("$.attachments[0].contentType", is("image/png")))
                .andExpect(jsonPath("$.attachments[0].sha256Checksum").isString())
                .andExpect(jsonPath("$.attachments[0].scanStatus", is("CLEAN")))
                .andExpect(jsonPath("$.attachments[0].downloadUrl", containsString("/download")));

        // Verify attachment stored in repository
        assertEquals(1, attachmentRepository.count());
    }

    @Test
    @DisplayName("F-03: Submit ticket with multiple attachments via multipart assigns all files")
    void shouldSubmitTicketWithMultipleAttachmentsSuccessfully() throws Exception {
        TicketSubmitRequest ticketRequest = new TicketSubmitRequest(
                "Multiple screenshots issue",
                "Two screenshots attached showing the regression",
                TicketType.BUG,
                "Operations",
                "Billing Service"
        );

        MockMultipartFile ticketPart = new MockMultipartFile(
                "ticket", "", "application/json", objectMapper.writeValueAsBytes(ticketRequest)
        );

        MockMultipartFile file1 = new MockMultipartFile(
                "files", "screen1.png", "image/png", VALID_PNG
        );
        MockMultipartFile file2 = new MockMultipartFile(
                "files", "screen2.png", "image/png", VALID_PNG
        );

        mockMvc.perform(multipart("/api/v1/tickets")
                        .file(ticketPart)
                        .file(file1)
                        .file(file2)
                        .header("Authorization", requesterToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ticketNumber", matchesPattern("^DOS-\\d{8}-\\d{4}$")))
                .andExpect(jsonPath("$.attachments", hasSize(2)))
                .andExpect(jsonPath("$.attachments[0].fileName", is("screen1.png")))
                .andExpect(jsonPath("$.attachments[1].fileName", is("screen2.png")));

        assertEquals(2, attachmentRepository.count());
    }

    @Test
    @DisplayName("F-03: Submit ticket via multipart without file attachments succeeds with empty attachments list")
    void shouldSubmitTicketWithMultipartAndEmptyAttachments() throws Exception {
        TicketSubmitRequest ticketRequest = new TicketSubmitRequest(
                "Text-only ticket sent via multipart form",
                "Multipart payload containing only the ticket JSON part",
                TicketType.REQUEST,
                "IT Helpdesk",
                "Laptop Access"
        );

        MockMultipartFile ticketPart = new MockMultipartFile(
                "ticket", "", "application/json", objectMapper.writeValueAsBytes(ticketRequest)
        );

        mockMvc.perform(multipart("/api/v1/tickets")
                        .file(ticketPart)
                        .header("Authorization", requesterToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ticketNumber", matchesPattern("^DOS-\\d{8}-\\d{4}$")))
                .andExpect(jsonPath("$.attachments", hasSize(0)));

        assertEquals(0, attachmentRepository.count());
    }

    @Test
    @DisplayName("F-03: Submit ticket via multipart with empty (zero-byte) file part ignores empty file")
    void shouldSubmitTicketWithEmptyFilePartIgnored() throws Exception {
        TicketSubmitRequest ticketRequest = new TicketSubmitRequest(
                "Ticket with zero-byte file input",
                "Client submitted an empty file input",
                TicketType.BUG,
                "Infrastructure",
                "VPN"
        );

        MockMultipartFile ticketPart = new MockMultipartFile(
                "ticket", "", "application/json", objectMapper.writeValueAsBytes(ticketRequest)
        );
        MockMultipartFile emptyFile = new MockMultipartFile(
                "files", "empty.png", "image/png", new byte[0]
        );

        mockMvc.perform(multipart("/api/v1/tickets")
                        .file(ticketPart)
                        .file(emptyFile)
                        .header("Authorization", requesterToken))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.attachments", hasSize(0)));

        assertEquals(0, attachmentRepository.count());
    }

    @Test
    @DisplayName("FR-27: Submitting file with invalid magic bytes returns 400 INVALID_FILE_TYPE")
    void shouldRejectInvalidMagicByteAttachment() throws Exception {
        TicketSubmitRequest ticketRequest = new TicketSubmitRequest(
                "Suspicious file test",
                "Testing magic byte detection",
                TicketType.BUG,
                null,
                null
        );

        MockMultipartFile ticketPart = new MockMultipartFile(
                "ticket", "", "application/json", objectMapper.writeValueAsBytes(ticketRequest)
        );

        byte[] fakeTextFile = "plain text disguised as image".getBytes();
        MockMultipartFile disguisedFile = new MockMultipartFile(
                "files", "fake.png", "image/png", fakeTextFile
        );

        mockMvc.perform(multipart("/api/v1/tickets")
                        .file(ticketPart)
                        .file(disguisedFile)
                        .header("Authorization", requesterToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("INVALID_FILE_TYPE")));
    }

    @Test
    @DisplayName("FR-36: Requester can retrieve their own submitted tickets via /my")
    void shouldRetrieveMyTickets() throws Exception {
        Ticket t1 = new Ticket("DOS-20261019-0001", "Ticket 1", "Desc 1", TicketType.BUG,
                requesterUser, "EMP-00123", "John Doe", "john.doe@company.com", "Engineering", "Bangalore-HQ", null);
        Ticket t2 = new Ticket("DOS-20261019-0002", "Ticket 2", "Desc 2", TicketType.REQUEST,
                requesterUser, "EMP-00123", "John Doe", "john.doe@company.com", "Engineering", "Bangalore-HQ", null);
        ticketRepository.saveAll(List.of(t1, t2));

        mockMvc.perform(get("/api/v1/tickets/my")
                        .header("Authorization", requesterToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.totalElements", is(2)));
    }

    @Test
    @DisplayName("FR-41: Unauthenticated request to /api/v1/tickets returns 401 Unauthorized")
    void shouldRejectUnauthenticatedSubmission() throws Exception {
        TicketSubmitRequest request = new TicketSubmitRequest("Title", "Desc", TicketType.BUG, null, null);

        mockMvc.perform(post("/api/v1/tickets")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }
}
