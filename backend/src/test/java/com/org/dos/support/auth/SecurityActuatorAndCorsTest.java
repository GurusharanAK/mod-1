package com.org.dos.support.auth;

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
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SecurityActuatorAndCorsTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private String userToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        User regularUser = userRepository.findByUsername("actuator_regular_user").orElseGet(() ->
                userRepository.save(new User("actuator_regular_user", passwordEncoder.encode("Pass@123"), "EMP-501",
                        "Regular User", "actuator_regular@dos.local", "Engineering", "HQ", "Lead", "123",
                        Set.of(Role.ROLE_REQUESTER))));
        userToken = "Bearer " + jwtTokenProvider.generateAccessToken(regularUser);

        User adminUser = userRepository.findByUsername("admin").orElseGet(() ->
                userRepository.save(new User("actuator_admin_user", passwordEncoder.encode("Pass@123"), "EMP-502",
                        "Admin User", "actuator_admin@dos.local", "IT", "HQ", "Director", "999",
                        Set.of(Role.ROLE_ADMINISTRATOR))));
        adminToken = "Bearer " + jwtTokenProvider.generateAccessToken(adminUser);
    }

    @Test
    @DisplayName("SEC-06: /actuator/health is publicly accessible for health checks without authentication")
    void testActuatorHealthIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("SEC-06: /actuator/metrics is blocked for unauthenticated callers")
    void testActuatorMetricsBlockedForUnauthenticated() throws Exception {
        mockMvc.perform(get("/actuator/metrics"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("SEC-06: /actuator/metrics is forbidden for non-admin authenticated users")
    void testActuatorMetricsForbiddenForRegularUser() throws Exception {
        mockMvc.perform(get("/actuator/metrics")
                        .header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("SEC-06: /actuator/metrics is accessible for administrator")
    void testActuatorMetricsAllowedForAdmin() throws Exception {
        mockMvc.perform(get("/actuator/metrics")
                        .header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("SEC-05: CORS preflight succeeds for allowed origin")
    void testCorsPreflightForAllowedOrigin() throws Exception {
        mockMvc.perform(options("/api/v1/tickets")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
    }
}

