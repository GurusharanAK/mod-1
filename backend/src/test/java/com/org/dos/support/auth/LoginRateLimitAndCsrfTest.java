package com.org.dos.support.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.audit.model.AuditChainLock;
import com.org.dos.support.audit.repository.AuditChainLockRepository;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.audit.service.AuditHashChainService;
import com.org.dos.support.auth.dto.LoginRequest;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.LoginRateLimitFilter;
import com.org.dos.support.integration.assignment.security.AssignmentWebhookSecurityService;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import com.org.dos.support.ticket.repository.TicketRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Verifies login sliding-window rate limits, CSRF Origin/double-submit protection,
 * atomic lockout behavior, and prod profile security gates (SEC-03, P2 §3.1).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:p2ratelimitdb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.triage.worker.db-sweep-ms=3600000"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginRateLimitAndCsrfTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private LoginRateLimitFilter rateLimitFilter;
    @Autowired private UserRepository userRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private AuditChainLockRepository auditChainLockRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private User testUser;

    @BeforeEach
    void setUp() {
        rateLimitFilter.clearBuckets();
        refreshTokenRepository.deleteAll();
        ticketRepository.deleteAll();
        userRepository.deleteAll();
        auditLogRepository.deleteAll();
        AuditChainLock lock = auditChainLockRepository.findById(1L).orElse(new AuditChainLock(1L));
        lock.setLastHash(AuditHashChainService.GENESIS_HASH);
        auditChainLockRepository.saveAndFlush(lock);

        testUser = userRepository.save(new User(
                "sec_user",
                passwordEncoder.encode("SecretPass123!"),
                "SEC-101",
                "Security Requester",
                "sec.user@dos.local",
                "Platform",
                "NYC",
                "Mgr",
                "+1-555-0199",
                Set.of(Role.ROLE_REQUESTER)
        ));
    }

    @Test
    @DisplayName("11 login attempts from same IP return 429 + Retry-After + security audit event")
    void shouldReturn429AndRetryAfterOn11thIpAttempt() throws Exception {
        for (int i = 1; i <= 10; i++) {
            String uniqueUsername = "probe_user_" + i;
            mockMvc.perform(post("/api/v1/auth/login")
                            .with(req -> { req.setRemoteAddr("10.20.30.40"); return req; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new LoginRequest(uniqueUsername, "wrong"))))
                    .andExpect(status().isUnauthorized());
        }

        mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> { req.setRemoteAddr("10.20.30.40"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("probe_user_11", "wrong"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.errorCode", is("RATE_LIMIT_EXCEEDED")));

        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "AUTH_RATE_LIMITED".equals(a.getAction())));
    }

    @Test
    @DisplayName("6 login attempts on same username across distinct IPs return 429 on 6th attempt")
    void shouldReturn429On6thUsernameAttemptAcrossIps() throws Exception {
        for (int i = 1; i <= 5; i++) {
            String ip = "192.168.10." + i;
            mockMvc.perform(post("/api/v1/auth/login")
                            .with(req -> { req.setRemoteAddr(ip); return req; })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new LoginRequest("sec_user", "wrong"))))
                    .andExpect(status().isUnauthorized());
        }

        mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> { req.setRemoteAddr("192.168.10.99"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("sec_user", "wrong"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60"));
    }

    @Test
    @DisplayName("Expired lockout automatically clears on subsequent valid login and resets failed count")
    void shouldClearExpiredLockoutOnValidLogin() throws Exception {
        testUser.setFailedLoginAttempts(5);
        testUser.setLockoutUntil(Instant.now().minusSeconds(10));
        userRepository.save(testUser);

        mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> { req.setRemoteAddr("172.16.1.10"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("sec_user", "SecretPass123!"))))
                .andExpect(status().isOk())
                .andExpect(cookie().exists("refreshToken"))
                .andExpect(cookie().exists("XSRF-TOKEN"));

        User updated = userRepository.findByUsername("sec_user").orElseThrow();
        assertEquals(0, updated.getFailedLoginAttempts());
        assertNull(updated.getLockoutUntil());
    }

    @Test
    @DisplayName("CSRF protection rejects untrusted Origin or missing XSRF header on cookie-bearing POST and allows valid pair")
    void shouldEnforceCsrfOriginAndDoubleSubmitTokenOnCookiePosts() throws Exception {
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .with(req -> { req.setRemoteAddr("172.16.1.11"); return req; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("sec_user", "SecretPass123!"))))
                .andExpect(status().isOk())
                .andReturn();

        Cookie refreshCookie = loginResult.getResponse().getCookie("refreshToken");
        Cookie xsrfCookie = loginResult.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(refreshCookie);
        assertNotNull(xsrfCookie);

        // Untrusted Origin -> 403 Forbidden (blocked by CORS + CSRF layer)
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie, xsrfCookie)
                        .header("Origin", "https://evil.attacker.example")
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue()))
                .andExpect(status().isForbidden());

        // Missing X-XSRF-TOKEN & X-Requested-With on trusted Origin -> 403 ACCESS_DENIED from CsrfOriginValidationFilter
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie, xsrfCookie)
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode", is("ACCESS_DENIED")))
                .andExpect(jsonPath("$.message", is("CSRF validation failed")));

        // Matching double-submit XSRF token + trusted Origin -> 200 OK
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie, xsrfCookie)
                        .header("Origin", "http://localhost:5173")
                        .header("X-XSRF-TOKEN", xsrfCookie.getValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());
    }

    @Test
    @DisplayName("AssignmentWebhookSecurityService fails startup when prod profile is active with verification disabled")
    void shouldRejectDisabledWebhookVerificationInProdProfile() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("spring.profiles.active", "prod");
        prodEnv.setActiveProfiles("prod");
        ProcessedWebhookEventRepository repo = org.mockito.Mockito.mock(ProcessedWebhookEventRepository.class);
        assertThrows(IllegalStateException.class, () -> new AssignmentWebhookSecurityService(
                "prod-secret-value-long-enough", 300, false, repo, prodEnv));
    }

    @Nested
    @SpringBootTest(properties = {
            "springdoc.swagger-ui.enabled=false",
            "springdoc.api-docs.enabled=false",
            "spring.data.redis.enabled=false",
            "spring.autoconfigure.exclude=org.redisson.spring.starter.RedissonAutoConfigurationV2,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration",
            "spring.datasource.url=jdbc:h2:mem:prodtestdb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "spring.datasource.driver-class-name=org.h2.Driver",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
            "dos.auth.jwt-secret=cHJvZF9qd3Rfc2VjcmV0X2tleV9tdXN0X2JlXzI1Nl9iaXRzX2xvbmchISE=",
            "dos.integrations.assignment.webhook.secret=prod-assignment-secret-2026",
            "dos.integrations.assignment.webhook.signature-verification-enabled=true",
            "dos.integrations.jira.webhook.secret=prod-jira-secret-2026",
            "dos.integrations.jira.token-encryption-key=cHJvZF9qaXJhX3Rva2VuX2tleV8zMl9ieXRlc18xMjM=",
            "dos.integrations.ado.webhook.secret=prod-ado-secret-2026",
            "spring.flyway.enabled=false",
            "dos.triage.worker.db-sweep-ms=3600000"
    })
    @AutoConfigureMockMvc
    @ActiveProfiles({"test", "prod"})
    class ProdSwaggerLockdownTest {

        @Autowired private MockMvc prodMockMvc;

        @Test
        @DisplayName("/v3/api-docs and /swagger-ui/index.html are blocked under prod profile")
        void shouldBlockSwaggerAndOpenApiInProdProfile() throws Exception {
            int docsStatus = prodMockMvc.perform(get("/v3/api-docs")).andReturn().getResponse().getStatus();
            int swaggerStatus = prodMockMvc.perform(get("/swagger-ui/index.html")).andReturn().getResponse().getStatus();
            assertTrue(docsStatus == 401 || docsStatus == 403 || docsStatus == 404,
                    "Expected /v3/api-docs blocked in prod, got " + docsStatus);
            assertTrue(swaggerStatus == 401 || swaggerStatus == 403 || swaggerStatus == 404,
                    "Expected /swagger-ui/index.html blocked in prod, got " + swaggerStatus);
        }
    }
}
