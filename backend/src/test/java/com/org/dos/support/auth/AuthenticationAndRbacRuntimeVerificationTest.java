package com.org.dos.support.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.dto.LoginRequest;
import com.org.dos.support.auth.model.RefreshToken;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.auth.service.AuthService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * End-to-end runtime verification of authentication, session lifecycle, and RBAC enforcement.
 * Batch 5F.1: Covers Phases 2 and 3 requirements comprehensively.
 * Traceability: FR-39, FR-40, FR-41, FR-42, NFR-17
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "dos.auth.rate-limit.enabled=false")
public class AuthenticationAndRbacRuntimeVerificationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private ObjectMapper objectMapper;

    private User requesterAlice;
    private User requesterBob;
    private User supportAgent;
    private User resolverUser;
    private User administrator;

    private String aliceToken;
    private String bobToken;
    private String agentToken;
    private String resolverToken;
    private String adminToken;

    private Ticket aliceTicket;

    @BeforeEach
    void setUp() {
        ticketRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        // 1. Seed Personas for all 4 roles
        requesterAlice = userRepository.save(new User(
                "alice_req", passwordEncoder.encode("Password@123"), "EMP-101",
                "Alice Requester", "alice@dos.local", "Engineering", "HQ", "Mgr 1", "+1-555-0101",
                Set.of(Role.ROLE_REQUESTER)
        ));

        requesterBob = userRepository.save(new User(
                "bob_req", passwordEncoder.encode("Password@123"), "EMP-102",
                "Bob Requester", "bob@dos.local", "Finance", "HQ", "Mgr 2", "+1-555-0102",
                Set.of(Role.ROLE_REQUESTER)
        ));

        supportAgent = userRepository.save(new User(
                "sam_agent", passwordEncoder.encode("Password@123"), "EMP-201",
                "Sam Agent", "sam@dos.local", "Support", "HQ", "Mgr 3", "+1-555-0201",
                Set.of(Role.ROLE_SUPPORT_AGENT)
        ));

        resolverUser = userRepository.save(new User(
                "ray_resolver", passwordEncoder.encode("Password@123"), "EMP-301",
                "Ray Resolver", "ray@dos.local", "Engineering", "HQ", "Mgr 4", "+1-555-0301",
                Set.of(Role.ROLE_RESOLVER)
        ));

        administrator = userRepository.save(new User(
                "dave_admin", passwordEncoder.encode("Password@123"), "EMP-901",
                "Dave Administrator", "dave@dos.local", "IT", "HQ", "Director", "+1-555-0901",
                Set.of(Role.ROLE_ADMINISTRATOR)
        ));

        aliceToken = "Bearer " + jwtTokenProvider.generateAccessToken(requesterAlice);
        bobToken = "Bearer " + jwtTokenProvider.generateAccessToken(requesterBob);
        agentToken = "Bearer " + jwtTokenProvider.generateAccessToken(supportAgent);
        resolverToken = "Bearer " + jwtTokenProvider.generateAccessToken(resolverUser);
        adminToken = "Bearer " + jwtTokenProvider.generateAccessToken(administrator);

        // 2. Seed Ticket for Alice
        aliceTicket = new Ticket(
                "DOS-20261105-0101",
                "Alice's Hardware Issue",
                "Laptop monitor flickering intermittently",
                TicketType.INCIDENT,
                requesterAlice,
                requesterAlice.getEmployeeId(),
                requesterAlice.getFullName(),
                requesterAlice.getEmail(),
                requesterAlice.getDepartment(),
                requesterAlice.getLocation(),
                requesterAlice.getManagerName()
        );
        aliceTicket.setStatus(TicketStatus.CLASSIFIED);
        aliceTicket.setPriority(TicketPriority.P3);
        aliceTicket = ticketRepository.save(aliceTicket);
    }

    // =========================================================================
    // Phase 2: Authentication Tests
    // =========================================================================

    @Test
    @DisplayName("Phase 2.1: Valid credentials produce a valid access token and HttpOnly refresh cookie")
    void testValidCredentialsProduceValidAccessToken() throws Exception {
        LoginRequest request = new LoginRequest("alice_req", "Password@123");

        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900))
                .andExpect(jsonPath("$.user.username").value("alice_req"))
                .andExpect(jsonPath("$.user.email").value("alice@dos.local"))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("refreshToken=")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Strict")))
                .andReturn();

        String token = objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
        assertTrue(jwtTokenProvider.validateToken(token));
        assertEquals("alice_req", jwtTokenProvider.getUsernameFromToken(token));
    }

    @Test
    @DisplayName("Phase 2.2: Invalid credentials are rejected with 401 Unauthorized")
    void testInvalidCredentialsRejected() throws Exception {
        LoginRequest request = new LoginRequest("alice_req", "WrongPassword!456");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Invalid username or password"));
    }

    @Test
    @DisplayName("Phase 2.3: Missing credentials are rejected with 400 Bad Request")
    void testMissingCredentialsRejected() throws Exception {
        LoginRequest request = new LoginRequest("", "");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.username").isNotEmpty())
                .andExpect(jsonPath("$.fieldErrors.password").isNotEmpty());
    }

    @Test
    @DisplayName("Phase 2.4: Expired access tokens are rejected with 401 Unauthorized")
    void testExpiredAccessTokenRejected() throws Exception {
        JwtTokenProvider expiredProvider = new JwtTokenProvider(JwtTokenProvider.KNOWN_DEV_SECRET, -5000L);
        String expiredToken = expiredProvider.generateAccessToken(requesterAlice);

        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + expiredToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_TOKEN"));
    }

    @Test
    @DisplayName("Phase 2.5: Invalid JWT signatures are rejected with 401 Unauthorized")
    void testInvalidJwtSignatureRejected() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(requesterAlice);
        String tamperedToken = token.substring(0, token.lastIndexOf('.') + 1) + "invalidsignature999";

        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + tamperedToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_TOKEN"));
    }

    @Test
    @DisplayName("Phase 2.6: Refresh-token rotation works and revokes previous token")
    void testRefreshTokenRotationWorks() throws Exception {
        // 1. Initial Login to obtain refresh cookie
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("alice_req", "Password@123"))))
                .andExpect(status().isOk())
                .andReturn();

        Cookie refreshCookie = loginResult.getResponse().getCookie("refreshToken");
        Cookie xsrfCookie = loginResult.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(refreshCookie);
        assertNotNull(xsrfCookie);
        String initialToken = refreshCookie.getValue();

        // 2. Perform refresh
        MvcResult refreshResult = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie, xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("refreshToken=")))
                .andReturn();

        Cookie rotatedCookie = refreshResult.getResponse().getCookie("refreshToken");
        assertNotNull(rotatedCookie);
        assertNotEquals(initialToken, rotatedCookie.getValue(), "Refresh token must rotate to a new value");

        // 3. Confirm in DB that initial token was marked revoked
        String initialHash = AuthService.hashToken(initialToken);
        RefreshToken initialEntity = refreshTokenRepository.findByTokenHash(initialHash).orElseThrow();
        assertTrue(initialEntity.isRevoked(), "Old refresh token must be revoked");
        assertEquals(AuthService.hashToken(rotatedCookie.getValue()), initialEntity.getReplacedByHash());
    }

    @Test
    @DisplayName("Phase 2.7: Reuse of an old refresh token is rejected and revokes all active tokens")
    void testReuseOfOldRefreshTokenRejected() throws Exception {
        // 1. Login
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("alice_req", "Password@123"))))
                .andExpect(status().isOk())
                .andReturn();

        Cookie firstCookie = loginResult.getResponse().getCookie("refreshToken");
        Cookie xsrfCookie = loginResult.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(firstCookie);
        assertNotNull(xsrfCookie);

        // 2. Legitimate rotation
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(firstCookie, xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue()))
                .andExpect(status().isOk());

        // 3. Attacker reuses the first (spent) refresh token
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(firstCookie, xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("REFRESH_TOKEN_REUSED"));

        // 4. Verify all tokens for Alice are now revoked
        List<RefreshToken> allTokens = refreshTokenRepository.findAll();
        assertFalse(allTokens.isEmpty());
        for (RefreshToken t : allTokens) {
            assertTrue(t.isRevoked(), "All user refresh tokens must be revoked upon reuse detection");
        }
    }

    @Test
    @DisplayName("Phase 2.8: Logout revokes the session and clears the cookie")
    void testLogoutRevokesSession() throws Exception {
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("alice_req", "Password@123"))))
                .andExpect(status().isOk())
                .andReturn();

        String accessToken = objectMapper.readTree(loginResult.getResponse().getContentAsString()).get("accessToken").asText();
        Cookie refreshCookie = loginResult.getResponse().getCookie("refreshToken");
        Cookie xsrfCookie = loginResult.getResponse().getCookie("XSRF-TOKEN");

        // Logout
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + accessToken)
                        .cookie(refreshCookie, xsrfCookie)
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue()))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

        // Attempting to use the revoked access token returns 401
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Phase 2.9: Locked accounts cannot authenticate after 5 failed attempts")
    void testLockedAccountsCannotAuthenticate() throws Exception {
        LoginRequest badRequest = new LoginRequest("alice_req", "WrongPass123");

        // 5 consecutive failed login attempts
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(badRequest)))
                    .andExpect(status().isUnauthorized());
        }

        // 6th attempt (even with valid password) is blocked with 403 ACCOUNT_LOCKED
        LoginRequest validRequest = new LoginRequest("alice_req", "Password@123");
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validRequest)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCOUNT_LOCKED"));
    }

    @Test
    @DisplayName("Phase 2.10: Authentication endpoints do not expose sensitive data (passwords, hashes, secrets)")
    void testAuthEndpointsDoNotExposeSensitiveInformation() throws Exception {
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("alice_req", "Password@123"))))
                .andExpect(status().isOk())
                .andReturn();

        String loginJson = loginResult.getResponse().getContentAsString();
        JsonNode root = objectMapper.readTree(loginJson);

        // Must not contain password, passwordHash, salt, or secrets
        assertFalse(root.has("password"));
        assertFalse(root.has("passwordHash"));
        assertFalse(root.has("secret"));
        if (root.has("user")) {
            JsonNode userNode = root.get("user");
            assertFalse(userNode.has("password"));
            assertFalse(userNode.has("passwordHash"));
        }

        // Check /api/v1/auth/me
        MvcResult meResult = mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk())
                .andReturn();

        String meJson = meResult.getResponse().getContentAsString();
        JsonNode meNode = objectMapper.readTree(meJson);
        assertFalse(meNode.has("password"));
        assertFalse(meNode.has("passwordHash"));
    }

    // =========================================================================
    // Phase 3: Role-Based Access Control (RBAC) Verification
    // =========================================================================

    @Test
    @DisplayName("Phase 3.1: REQUESTER role has Requester Portal permissions only")
    void testRequesterRolePermissions() throws Exception {
        // Can access personal tickets
        mockMvc.perform(get("/api/v1/tickets/my").header("Authorization", aliceToken))
                .andExpect(status().isOk());

        // CANNOT access Agent Console (Browse all tickets)
        mockMvc.perform(get("/api/v1/tickets").header("Authorization", aliceToken))
                .andExpect(status().isForbidden());

        // CANNOT access Assignment operations
        mockMvc.perform(get("/api/v1/assignments/" + aliceTicket.getId() + "/history").header("Authorization", aliceToken))
                .andExpect(status().isForbidden());

        // CANNOT access Admin Console (Configurations)
        mockMvc.perform(get("/api/v1/admin/configs").header("Authorization", aliceToken))
                .andExpect(status().isForbidden());

        // CANNOT access Audit Verification
        mockMvc.perform(post("/api/v1/admin/audit-logs/verify").header("Authorization", aliceToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Phase 3.2: SUPPORT_AGENT role has Requester Portal and Agent Console permissions")
    void testSupportAgentRolePermissions() throws Exception {
        // Requester portal
        mockMvc.perform(get("/api/v1/tickets/my").header("Authorization", agentToken))
                .andExpect(status().isOk());

        // Agent console: Browse all tickets
        mockMvc.perform(get("/api/v1/tickets").header("Authorization", agentToken))
                .andExpect(status().isOk());

        // Agent console: Assignment history
        mockMvc.perform(get("/api/v1/assignments/" + aliceTicket.getId() + "/history").header("Authorization", agentToken))
                .andExpect(status().isOk());

        // CANNOT access Admin Console
        mockMvc.perform(get("/api/v1/admin/configs").header("Authorization", agentToken))
                .andExpect(status().isForbidden());

        // CANNOT access Audit Verification
        mockMvc.perform(post("/api/v1/admin/audit-logs/verify").header("Authorization", agentToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Phase 3.3: RESOLVER role has Requester Portal and Resolver Console permissions")
    void testResolverRolePermissions() throws Exception {
        // Requester portal
        mockMvc.perform(get("/api/v1/tickets/my").header("Authorization", resolverToken))
                .andExpect(status().isOk());

        // Resolver console: Browse all tickets
        mockMvc.perform(get("/api/v1/tickets").header("Authorization", resolverToken))
                .andExpect(status().isOk());

        // Resolver console: Assignment history
        mockMvc.perform(get("/api/v1/assignments/" + aliceTicket.getId() + "/history").header("Authorization", resolverToken))
                .andExpect(status().isOk());

        // CANNOT access Admin Console
        mockMvc.perform(get("/api/v1/admin/configs").header("Authorization", resolverToken))
                .andExpect(status().isForbidden());

        // CANNOT access Audit Verification
        mockMvc.perform(post("/api/v1/admin/audit-logs/verify").header("Authorization", resolverToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Phase 3.4: ADMINISTRATOR role has access to all consoles and endpoints")
    void testAdministratorRolePermissions() throws Exception {
        // Requester portal
        mockMvc.perform(get("/api/v1/tickets/my").header("Authorization", adminToken))
                .andExpect(status().isOk());

        // Agent / Resolver console: Browse all tickets
        mockMvc.perform(get("/api/v1/tickets").header("Authorization", adminToken))
                .andExpect(status().isOk());

        // Assignment operations
        mockMvc.perform(get("/api/v1/assignments/" + aliceTicket.getId() + "/history").header("Authorization", adminToken))
                .andExpect(status().isOk());

        // Admin Console: System configs
        mockMvc.perform(get("/api/v1/admin/configs").header("Authorization", adminToken))
                .andExpect(status().isOk());

        // Admin Console: Audit verification
        mockMvc.perform(post("/api/v1/admin/audit-logs/verify").header("Authorization", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isChainValid").value(true));
    }

    @Test
    @DisplayName("Phase 3.5: Unauthenticated requests receive HTTP 401 Unauthorized")
    void testUnauthenticatedRequestsReceive401() throws Exception {
        mockMvc.perform(get("/api/v1/tickets"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/admin/configs"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Phase 3.6: IDOR Protection: Requester cannot access another user's tickets")
    void testIdorProtectionAcrossRequesters() throws Exception {
        // Alice can access her own ticket
        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId()).header("Authorization", aliceToken))
                .andExpect(status().isOk());

        // Bob cannot access Alice's ticket (403 Forbidden)
        mockMvc.perform(get("/api/v1/tickets/" + aliceTicket.getId()).header("Authorization", bobToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    @DisplayName("Phase 3.7: Users cannot elevate privileges via spoofed request headers or body")
    void testPrivilegeElevationPrevention() throws Exception {
        // Requester attempts to elevate privileges via spoofed header (X-Role, Role, Authorization override)
        mockMvc.perform(get("/api/v1/admin/configs")
                        .header("Authorization", aliceToken)
                        .header("X-Role", "ROLE_ADMINISTRATOR")
                        .header("Role", "ADMIN"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }
}

