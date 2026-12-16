package com.org.dos.support.p0;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.audit.model.AuditLog;
import com.org.dos.support.audit.model.AuditChainLock;
import com.org.dos.support.audit.repository.AuditChainLockRepository;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.audit.service.AuditHashChainService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.dto.ChangePasswordRequest;
import com.org.dos.support.auth.dto.LoginRequest;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.auth.service.AuthService;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end Milestone P0 verification suite covering:
 * - JWT kid key rotation
 * - Inactive/locked account rejection & expired-token logout
 * - Change-password & admin session revocation via tokenRevokedBefore
 * - SRS state-machine guards (RBAC-before-matrix, multi-role requester, resolver department scope)
 * - Duplicate reference, closedAt/reopenEligibleUntil, and optimistic locking (expectedVersion & If-Match)
 * - Deterministic single-INSERT audit hash chaining
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MilestoneP0VerificationIntegrationTest {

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
    private TicketStatusHistoryRepository historyRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private AuditChainLockRepository auditChainLockRepository;

    @Autowired
    private AuditService auditService;

    @Autowired
    private TicketStateMachineService stateMachineService;

    @Autowired
    private AuthService authService;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private User requester;
    private User otherRequester;
    private User multiRoleUser;
    private User otherResolver;
    private User admin;

    @BeforeEach
    void setUp() {
        auditLogRepository.deleteAll();
        AuditChainLock lock = auditChainLockRepository.findById(1L).orElse(new AuditChainLock(1L));
        lock.setLastHash(AuditHashChainService.GENESIS_HASH);
        auditChainLockRepository.saveAndFlush(lock);
        historyRepository.deleteAll();
        ticketRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        requester = userRepository.save(new User(
                "p0_req", passwordEncoder.encode("Password@123"),
                "EMP-P01", "P0 Requester", "p0_req@dos.local",
                "Engineering", "HQ", "Lead", "+1-555-1001", Set.of(Role.ROLE_REQUESTER)));

        otherRequester = userRepository.save(new User(
                "p0_other_req", passwordEncoder.encode("Password@123"),
                "EMP-P02", "P0 Other Req", "p0_other@dos.local",
                "Engineering", "HQ", "Lead", "+1-555-1002", Set.of(Role.ROLE_REQUESTER)));

        multiRoleUser = userRepository.save(new User(
                "p0_multi", passwordEncoder.encode("Password@123"),
                "EMP-P03", "P0 Multi Role", "p0_multi@dos.local",
                "IT Support", "HQ", "Lead", "+1-555-1003",
                Set.of(Role.ROLE_REQUESTER, Role.ROLE_RESOLVER)));

        otherResolver = userRepository.save(new User(
                "p0_other_res", passwordEncoder.encode("Password@123"),
                "EMP-P04", "P0 Other Resolver", "p0_res2@dos.local",
                "HR & Facilities", "HQ", "Lead", "+1-555-1004", Set.of(Role.ROLE_RESOLVER)));

        admin = userRepository.save(new User(
                "p0_admin", passwordEncoder.encode("Password@123"),
                "EMP-P05", "P0 Admin", "p0_admin@dos.local",
                "IT Operations", "HQ", "Exec", "+1-555-1005", Set.of(Role.ROLE_ADMINISTRATOR)));
    }

    @Test
    @DisplayName("P0 §3.2: Multi-key JWT rotation validates prior kid tokens and rejects unknown kid")
    void testJwtKeyRotationValidation() {
        String oldSecret = Base64.getEncoder().encodeToString(
                "old-signing-secret-at-least-32-bytes-long-001".getBytes(StandardCharsets.UTF_8));
        String newSecret = Base64.getEncoder().encodeToString(
                "new-signing-secret-at-least-32-bytes-long-002".getBytes(StandardCharsets.UTF_8));
        String unrelatedSecret = Base64.getEncoder().encodeToString(
                "unrelated-secret-at-least-32-bytes-long-003".getBytes(StandardCharsets.UTF_8));

        JwtTokenProvider oldProvider = new JwtTokenProvider(oldSecret, 900_000L);
        String oldToken = oldProvider.generateAccessToken(requester);

        JwtTokenProvider rotatedProvider = new JwtTokenProvider(
                "", "k2:" + newSecret + ",v1:" + oldSecret, 900_000L, null);
        String newToken = rotatedProvider.generateAccessToken(requester);

        assertTrue(rotatedProvider.validateToken(newToken));
        assertTrue(rotatedProvider.validateToken(oldToken), "Rotated provider must accept previous kid token");

        JwtTokenProvider unknownProvider = new JwtTokenProvider(unrelatedSecret, 900_000L);
        String foreignToken = unknownProvider.generateAccessToken(requester);
        assertFalse(rotatedProvider.validateToken(foreignToken));
    }

    @Test
    @DisplayName("P0 §3.2: Inactive or locked accounts reject existing JWTs and refresh tokens")
    void testInactiveAndLockedAccountRejection() throws Exception {
        String activeJwt = jwtTokenProvider.generateAccessToken(requester);
        AuthService.AuthResult loginResult = authService.login(new LoginRequest("p0_req", "Password@123"));

        // Lock user
        requester.setLockoutUntil(Instant.now().plus(15, ChronoUnit.MINUTES));
        userRepository.save(requester);

        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
                .andExpect(status().isUnauthorized());

        BusinessException refreshEx = assertThrows(BusinessException.class,
                () -> authService.refreshAccessToken(loginResult.rawRefreshToken()));
        assertEquals(ErrorCode.ACCOUNT_LOCKED, refreshEx.getErrorCode());

        // Unlock but deactivate
        requester.setLockoutUntil(null);
        requester.setActive(false);
        userRepository.save(requester);

        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + activeJwt))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("P0 §3.2: Expired access token can still invoke /logout and clear refresh cookie")
    void testLogoutAllowedWithExpiredAccessToken() throws Exception {
        String secret = "c2VjdXJlX2p3dF9zZWNyZXRfa2V5X2Zvcl9kb3Nfc3VwcG9ydF9idWdfcmFpc2luZ19hcHBsaWNhdGlvbl8yMDI2IQ==";
        JwtTokenProvider expiredProvider = new JwtTokenProvider(secret, -5_000L);
        String expiredToken = expiredProvider.generateAccessToken(requester);

        AuthService.AuthResult loginResult = authService.login(new LoginRequest("p0_req", "Password@123"));

        mockMvc.perform(post("/api/v1/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredToken)
                        .cookie(new Cookie("refreshToken", loginResult.rawRefreshToken()))
                        .header("Origin", "http://localhost")
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

        String hash = AuthService.hashToken(loginResult.rawRefreshToken());
        assertTrue(refreshTokenRepository.findByTokenHash(hash).orElseThrow().isRevoked());
    }

    @Test
    @DisplayName("P0 §3.2: Password change and admin session revocation immediately invalidate existing JWTs")
    void testChangePasswordAndAdminRevocation() throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("p0_req", "Password@123"))))
                .andExpect(status().isOk())
                .andReturn();

        String oldToken = objectMapper.readTree(loginRes.getResponse().getContentAsString())
                .path("accessToken").asText();

        mockMvc.perform(post("/api/v1/auth/change-password")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ChangePasswordRequest("Password@123", "NewStrong@456"))))
                .andExpect(status().isNoContent());

        // Old token rejected immediately
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("TOKEN_REVOKED"));

        // Re-login with new password succeeds even in same second
        MvcResult reloginRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("p0_req", "NewStrong@456"))))
                .andExpect(status().isOk())
                .andReturn();
        String newToken = objectMapper.readTree(reloginRes.getResponse().getContentAsString())
                .path("accessToken").asText();

        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newToken))
                .andExpect(status().isOk());

        // Admin revoke-tokens invalidates newToken too
        String adminToken = jwtTokenProvider.generateAccessToken(admin);
        mockMvc.perform(post("/api/v1/admin/users/" + requester.getId() + "/revoke-tokens")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("P0 §3.3: RBAC-before-matrix, multi-role requester, resolver scope, DUPLICATE/CLOSED/REOPENED, and 409 Conflict")
    void testStateMachineHardeningAndOptimisticLocking() throws Exception {
        Ticket ticket = new Ticket(
                "DOS-20261125-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase(),
                "Multi-role and locking verification",
                "Full P0 state machine validation",
                TicketType.REQUEST,
                multiRoleUser,
                multiRoleUser.getEmployeeId(),
                multiRoleUser.getFullName(),
                multiRoleUser.getEmail(),
                multiRoleUser.getDepartment(),
                multiRoleUser.getLocation(),
                multiRoleUser.getManagerName(),
                multiRoleUser.getContactPhone());
        ticket.setStatus(TicketStatus.ASSIGNED);
        ticket.setAssignedUser(multiRoleUser);
        ticket.setAssignedTeam("IT Support");
        ticket = ticketRepository.save(ticket);

        String multiToken = "Bearer " + jwtTokenProvider.generateAccessToken(multiRoleUser);
        String otherReqToken = "Bearer " + jwtTokenProvider.generateAccessToken(otherRequester);
        String otherResToken = "Bearer " + jwtTokenProvider.generateAccessToken(otherResolver);
        String adminToken = "Bearer " + jwtTokenProvider.generateAccessToken(admin);

        // 1. RBAC checked BEFORE transition matrix (non-owner requesting illegal jump gets 403, not 400)
        mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, otherReqToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.CLOSED, "nope", null, null, null))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));

        // 2. Different-department unassigned resolver blocked with 403
        mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, otherResToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.IN_PROGRESS, "taking over", null, null, null))))
                .andExpect(status().isForbidden());

        // 3. Optimistic locking: If-Match matching succeeds, stale If-Match returns 409 Conflict
        MvcResult step1 = mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, multiToken)
                        .header(HttpHeaders.IF_MATCH, "\"" + ticket.getVersion() + "\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.IN_PROGRESS, "starting work", null, null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_PROGRESS"))
                .andReturn();

        int currentVersion = objectMapper.readTree(step1.getResponse().getContentAsString())
                .path("version").asInt();

        mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, multiToken)
                        .header(HttpHeaders.IF_MATCH, "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.RESOLVED, "fixed", "patched", "CODE", null))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CONCURRENT_MODIFICATION"));

        // Resolve using expectedVersion
        mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, multiToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.RESOLVED, "resolved", "patched", "CODE", null, currentVersion))))
                .andExpect(status().isOk());

        // 4. Multi-role requester can close and reopen their own ticket
        mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, multiToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.CLOSED, "confirmed", null, null, null))))
                .andExpect(status().isOk());

        Ticket closedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertNotNull(closedTicket.getClosedAt());
        assertNotNull(closedTicket.getReopenEligibleUntil());

        mockMvc.perform(post("/api/v1/tickets/" + ticket.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, multiToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.REOPENED, "recurred", null, null, null))))
                .andExpect(status().isOk());

        Ticket reopenedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertNull(reopenedTicket.getResolvedAt());
        assertNull(reopenedTicket.getClosedAt());

        // 5. DUPLICATE requires duplicateOfTicketNumber and persists it
        Ticket dupCandidate = new Ticket(
                "DOS-20261125-DUP1", "Dup Ticket", "Desc", TicketType.BUG,
                requester, requester.getEmployeeId(), requester.getFullName(),
                requester.getEmail(), requester.getDepartment(), requester.getLocation(), null, null);
        dupCandidate.setStatus(TicketStatus.CLASSIFIED);
        dupCandidate = ticketRepository.save(dupCandidate);

        mockMvc.perform(post("/api/v1/tickets/" + dupCandidate.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.DUPLICATE, "dup of primary", null, null, null))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/tickets/" + dupCandidate.getId() + "/transitions")
                        .header(HttpHeaders.AUTHORIZATION, adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new StatusTransitionRequest(TicketStatus.DUPLICATE, "dup of primary", null, null, ticket.getTicketNumber()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DUPLICATE"));

        assertEquals(ticket.getTicketNumber(),
                ticketRepository.findById(dupCandidate.getId()).orElseThrow().getDuplicateOfTicketNumber());

        // 6. Verify single-INSERT audit chain holds across all operations
        mockMvc.perform(post("/api/v1/admin/audit-logs/verify")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isChainValid").value(true));
        List<AuditLog> logs = auditLogRepository.findAllByOrderByIdAsc();
        assertTrue(logs.size() >= 5);
        assertTrue(logs.stream().allMatch(l -> l.getEventUuid() != null && !l.getEventUuid().isBlank()));
    }
}
