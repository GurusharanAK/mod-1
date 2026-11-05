package com.org.dos.support.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.dto.DevLoginRequest;
import com.org.dos.support.auth.dto.LoginRequest;
import com.org.dos.support.auth.dto.TokenResponse;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.springframework.context.annotation.Import;
import com.org.dos.support.auth.repository.RefreshTokenRepository;

/**
 * Integration tests verifying RBAC authorization, Dev Login, and JWT enforcement across endpoints.
 * Traceability: FR-39, FR-41, FR-42
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RbacSecurityIntegrationTest.TestSecuredController.class)
class RbacSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private ObjectMapper objectMapper;

    private User requesterUser;
    private User adminUser;
    private String requesterToken;
    private String adminToken;

    @RestController
    static class TestSecuredController {
        @GetMapping("/api/v1/test/admin-only")
        @PreAuthorize("hasRole('ADMINISTRATOR')")
        public String adminOnly() {
            return "ADMIN_ACCESS_GRANTED";
        }

        @GetMapping("/api/v1/test/requester-only")
        @PreAuthorize("hasRole('REQUESTER')")
        public String requesterOnly() {
            return "REQUESTER_ACCESS_GRANTED";
        }
    }

    @BeforeEach
    void setUp() {
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        requesterUser = new User(
                "requester",
                passwordEncoder.encode("Password@123"),
                "EMP-001",
                "Alice Requester",
                "requester@dos.local",
                "Engineering",
                "Building A",
                "John Lead",
                "+1-555-0101",
                Set.of(Role.ROLE_REQUESTER)
        );
        userRepository.save(requesterUser);
        requesterToken = jwtTokenProvider.generateAccessToken(requesterUser);

        adminUser = new User(
                "admin",
                passwordEncoder.encode("Password@123"),
                "EMP-004",
                "Dana Admin",
                "admin@dos.local",
                "IT Operations",
                "HQ",
                "Exec",
                "+1-555-0104",
                Set.of(Role.ROLE_ADMINISTRATOR)
        );
        userRepository.save(adminUser);
        adminToken = jwtTokenProvider.generateAccessToken(adminUser);
    }

    @Test
    @DisplayName("FR-39: Login via /api/v1/auth/login returns valid JWT token")
    void testAuthLoginEndpoint() throws Exception {
        LoginRequest loginRequest = new LoginRequest("requester", "Password@123");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.username").value("requester"))
                .andExpect(jsonPath("$.user.employeeId").value("EMP-001"));
    }

    @Test
    @DisplayName("FR-41: Requester accessing admin endpoint receives 403 Forbidden")
    void testRequesterAccessingAdminEndpointForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/test/admin-only")
                        .header("Authorization", "Bearer " + requesterToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("FR-41: Administrator accessing admin endpoint receives 200 OK")
    void testAdminAccessingAdminEndpointSuccess() throws Exception {
        mockMvc.perform(get("/api/v1/test/admin-only")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("FR-41: Requester accessing requester endpoint receives 200 OK")
    void testRequesterAccessingRequesterEndpointSuccess() throws Exception {
        mockMvc.perform(get("/api/v1/test/requester-only")
                        .header("Authorization", "Bearer " + requesterToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("FR-42: Dev login endpoint allows instantaneous role switching")
    void testDevLoginEndpoint() throws Exception {
        DevLoginRequest devRequest = new DevLoginRequest("ADMIN");

        mockMvc.perform(post("/api/v1/auth/dev-login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(devRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.user.roles[0]").value("ROLE_ADMINISTRATOR"));
    }

    @Test
    @DisplayName("F-10: Login sets HttpOnly, SameSite=Strict, Path=/api/v1/auth cookie")
    void testAuthCookieConfiguration() throws Exception {
        LoginRequest loginRequest = new LoginRequest("requester", "Password@123");

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString("refreshToken=")))
                .andExpect(header().string("Set-Cookie", containsString("HttpOnly")))
                .andExpect(header().string("Set-Cookie", containsString("SameSite=Strict")))
                .andExpect(header().string("Set-Cookie", containsString("Path=/api/v1/auth")));
    }

    @Test
    @DisplayName("F-10: Cookie sets Secure flag when request is routed via HTTPS / X-Forwarded-Proto")
    void testAuthCookieSecureUnderHttps() throws Exception {
        LoginRequest loginRequest = new LoginRequest("requester", "Password@123");

        mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Forwarded-Proto", "https")
                        .secure(true)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginRequest)))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString("Secure")));
    }

    @Test
    @DisplayName("F-10: Logout clears refreshToken cookie with Max-Age=0")
    void testLogoutClearsCookie() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + requesterToken))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Set-Cookie", containsString("Max-Age=0")));
    }
}
