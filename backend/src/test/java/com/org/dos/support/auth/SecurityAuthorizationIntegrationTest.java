package com.org.dos.support.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.attachment.model.AttachmentScanStatus;
import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.attachment.service.StorageService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end integration tests verifying IDOR protection, requester ownership checks,
 * and RBAC enforcement for tickets, attachments, and ticket history.
 * Traceability: F-06, Additional Authorization Audit (IDOR)
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SecurityAuthorizationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private TicketAttachmentRepository attachmentRepository;

    @Autowired
    private StorageService storageService;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private User alice;
    private User bob;
    private User agent;
    private User admin;

    private String aliceToken;
    private String bobToken;
    private String agentToken;
    private String adminToken;

    private Ticket aliceTicket;
    private Ticket bobTicket;
    private TicketAttachment aliceAttachment;

    private static final byte[] VALID_PNG = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D
    };

    @BeforeEach
    void setUp() throws Exception {
        attachmentRepository.deleteAll();
        ticketRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        alice = userRepository.save(new User(
                "sec_alice", passwordEncoder.encode("Password@123"),
                "EMP-101-SEC", "Alice Smith", "sec-alice@dos.local",
                "Product", "Building A", "Lead A", "+1-555-0101",
                Set.of(Role.ROLE_REQUESTER)
        ));

        bob = userRepository.save(new User(
                "sec_bob", passwordEncoder.encode("Password@123"),
                "EMP-102-SEC", "Bob Jones", "sec-bob@dos.local",
                "Finance", "Building B", "Lead B", "+1-555-0102",
                Set.of(Role.ROLE_REQUESTER)
        ));

        agent = userRepository.save(new User(
                "sec_support_agent", passwordEncoder.encode("Password@123"),
                "EMP-201-SEC", "Sam Agent", "sec-sam@dos.local",
                "Support", "HQ", "Support Mgr", "+1-555-0201",
                Set.of(Role.ROLE_SUPPORT_AGENT)
        ));

        admin = userRepository.save(new User(
                "sec_admin_user", passwordEncoder.encode("Password@123"),
                "EMP-901-SEC", "Amy Admin", "sec-amy@dos.local",
                "IT Operations", "HQ", "IT VP", "+1-555-0901",
                Set.of(Role.ROLE_ADMINISTRATOR)
        ));

        aliceToken = "Bearer " + jwtTokenProvider.generateAccessToken(alice);
        bobToken = "Bearer " + jwtTokenProvider.generateAccessToken(bob);
        agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(agent);
        adminToken = "Bearer " + jwtTokenProvider.generateAccessToken(admin);

        aliceTicket = new Ticket(
                "DOS-20261105-0001",
                "Alice's Private Issue",
                "Alice's confidential ticket description",
                TicketType.INCIDENT,
                alice,
                alice.getEmployeeId(),
                alice.getFullName(),
                alice.getEmail(),
                alice.getDepartment(),
                alice.getLocation(),
                alice.getManagerName()
        );
        aliceTicket.setStatus(TicketStatus.CLASSIFIED);
        aliceTicket.setPriority(TicketPriority.P3);
        aliceTicket = ticketRepository.save(aliceTicket);

        bobTicket = new Ticket(
                "DOS-20261105-0002",
                "Bob's Issue",
                "Bob's ticket description",
                TicketType.REQUEST,
                bob,
                bob.getEmployeeId(),
                bob.getFullName(),
                bob.getEmail(),
                bob.getDepartment(),
                bob.getLocation(),
                bob.getManagerName()
        );
        bobTicket.setStatus(TicketStatus.SUBMITTED);
        bobTicket.setPriority(TicketPriority.P4);
        bobTicket = ticketRepository.save(bobTicket);

        // Store attachment for Alice's ticket
        String storageKey = "attachments/test-" + UUID.randomUUID() + ".png";
        storageService.storeFile(storageKey, new ByteArrayInputStream(VALID_PNG), "image/png", (long) VALID_PNG.length);

        aliceAttachment = new TicketAttachment(
                aliceTicket,
                "alice-screenshot.png",
                storageKey,
                "image/png",
                (long) VALID_PNG.length,
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                AttachmentScanStatus.CLEAN,
                alice
        );
        aliceAttachment = attachmentRepository.save(aliceAttachment);
    }

    // =========================================================================
    // F-06: Attachment IDOR Tests
    // =========================================================================

    @Test
    @DisplayName("F-06: Requester Bob cannot download Alice's attachment by ID (returns 403 Forbidden)")
    void requesterCannotAccessAnotherRequestersAttachmentById() throws Exception {
        mockMvc.perform(get("/api/v1/attachments/" + aliceAttachment.getId() + "/download")
                        .header("Authorization", bobToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));
    }

    @Test
    @DisplayName("F-06: Requester Bob cannot access Alice's attachment by storageKey (returns 403 Forbidden)")
    void requesterCannotAccessAnotherRequestersAttachmentByStorageKey() throws Exception {
        mockMvc.perform(get("/api/v1/attachments/file")
                        .param("key", aliceAttachment.getStorageKey())
                        .header("Authorization", bobToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));
    }

    @Test
    @DisplayName("F-06: Requester Alice can access her own attachment by storageKey (returns 200 OK)")
    void requesterCanAccessOwnAttachmentByStorageKey() throws Exception {
        mockMvc.perform(get("/api/v1/attachments/file")
                        .param("key", aliceAttachment.getStorageKey())
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("F-06: Requester Alice can download her own attachment (returns 200 OK)")
    void requesterCanAccessOwnAttachment() throws Exception {
        mockMvc.perform(get("/api/v1/attachments/" + aliceAttachment.getId() + "/download")
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("F-06: Support agent and Administrator can download any ticket attachment (returns 200 OK)")
    void staffRolesCanAccessAnyAttachment() throws Exception {
        mockMvc.perform(get("/api/v1/attachments/" + aliceAttachment.getId() + "/download")
                        .header("Authorization", agentToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/attachments/" + aliceAttachment.getId() + "/download")
                        .header("Authorization", adminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("F-06: Unauthenticated user cannot download attachments (returns 401 Unauthorized)")
    void unauthenticatedCannotAccessAttachment() throws Exception {
        mockMvc.perform(get("/api/v1/attachments/" + aliceAttachment.getId() + "/download"))
                .andExpect(status().isUnauthorized());
    }

    // =========================================================================
    // Additional Authorization Audit: Ticket Retrieval IDOR Tests
    // =========================================================================

    @Test
    @DisplayName("IDOR: Requester Bob cannot view Alice's ticket by ID (returns 403 Forbidden)")
    void requesterCannotAccessAnotherRequestersTicketById() throws Exception {
        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId())
                        .header("Authorization", bobToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));
    }

    @Test
    @DisplayName("IDOR: Requester Bob cannot view Alice's ticket by ticketNumber (returns 403 Forbidden)")
    void requesterCannotAccessAnotherRequestersTicketByNumber() throws Exception {
        mockMvc.perform(get("/api/v1/tickets/number/" + aliceTicket.getTicketNumber())
                        .header("Authorization", bobToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));
    }

    @Test
    @DisplayName("IDOR: Requester Alice can view her own ticket by ID and ticketNumber (returns 200 OK)")
    void requesterCanAccessOwnTicket() throws Exception {
        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId())
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketNumber", is(aliceTicket.getTicketNumber())));

        mockMvc.perform(get("/api/v1/tickets/number/" + aliceTicket.getTicketNumber())
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketNumber", is(aliceTicket.getTicketNumber())));
    }

    @Test
    @DisplayName("IDOR: Support agent and Administrator can view any ticket (returns 200 OK)")
    void staffRolesCanAccessAnyTicket() throws Exception {
        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId())
                        .header("Authorization", agentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketNumber", is(aliceTicket.getTicketNumber())));

        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId())
                        .header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketNumber", is(aliceTicket.getTicketNumber())));
    }

    // =========================================================================
    // Additional Authorization Audit: Ticket History IDOR Tests
    // =========================================================================

    @Test
    @DisplayName("IDOR: Requester Bob cannot view Alice's ticket history (returns 403 Forbidden)")
    void requesterCannotAccessAnotherRequestersTicketHistory() throws Exception {
        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId() + "/history")
                        .header("Authorization", bobToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")));
    }

    @Test
    @DisplayName("IDOR: Requester Alice can view her own ticket history (returns 200 OK)")
    void requesterCanAccessOwnTicketHistory() throws Exception {
        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId() + "/history")
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("IDOR: Support agent and Administrator can view any ticket history (returns 200 OK)")
    void staffRolesCanAccessAnyTicketHistory() throws Exception {
        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId() + "/history")
                        .header("Authorization", agentToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId() + "/history")
                        .header("Authorization", adminToken))
                .andExpect(status().isOk());
    }
}
