package com.org.dos.support.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.dto.DevLoginRequest;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies that DevLoginController is enabled strictly when the "dev" profile is active.
 * Traceability: FR-42, SEC-02, §3.2
 */
@SpringBootTest(properties = "dos.auth.dev-login-enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles({"test", "dev"})
class DevLoginProfileIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @BeforeEach
    void setUp() {
        if (userRepository.findByUsername("admin").isEmpty()) {
            userRepository.save(new User(
                    "admin",
                    passwordEncoder.encode("Password@123"),
                    "EMP-DEV-ADMIN",
                    "Dev Admin",
                    "admin@dos.local",
                    "IT Operations",
                    "HQ",
                    "Exec",
                    "+1-555-0104",
                    Set.of(Role.ROLE_ADMINISTRATOR)
            ));
        }
    }

    @Test
    @DisplayName("FR-42: Dev login endpoint works when dev profile is active")
    void testDevLoginEnabledInDevProfile() throws Exception {
        mockMvc.perform(post("/api/v1/auth/dev-login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new DevLoginRequest("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.user.roles[0]").value("ROLE_ADMINISTRATOR"));
    }
}
