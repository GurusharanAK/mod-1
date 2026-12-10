package com.org.dos.support.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.admin.dto.CreateMemberRequest;
import com.org.dos.support.admin.dto.UpdateMemberRolesRequest;
import com.org.dos.support.audit.model.AuditLog;
import com.org.dos.support.audit.repository.AuditLogRepository;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for Administrator Members Management endpoints:
 * listing/searching members, creating accounts with temporary credentials,
 * updating roles with immediate session revocation, self-lockout guard, and RBAC.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminMemberManagementIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private AuditLogRepository auditRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private User admin;
    private User requester;
    private User agent;
    private User resolver;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);

        admin = userRepository.save(new User(
                "admin-" + suffix, passwordEncoder.encode("Password@123"), "EMP-ADM-" + suffix,
                "Admin User", "admin-" + suffix + "@dos.local",
                "IT Operations", "HQ", null, null, Set.of(Role.ROLE_ADMINISTRATOR)));

        requester = userRepository.save(new User(
                "req-" + suffix, passwordEncoder.encode("Password@123"), "EMP-REQ-" + suffix,
                "Requester User", "req-" + suffix + "@dos.local",
                "Engineering", "HQ", null, null, Set.of(Role.ROLE_REQUESTER)));

        agent = userRepository.save(new User(
                "agt-" + suffix, passwordEncoder.encode("Password@123"), "EMP-AGT-" + suffix,
                "Agent User", "agt-" + suffix + "@dos.local",
                "Support", "HQ", null, null, Set.of(Role.ROLE_SUPPORT_AGENT)));

        resolver = userRepository.save(new User(
                "res-" + suffix, passwordEncoder.encode("Password@123"), "EMP-RES-" + suffix,
                "Resolver User", "res-" + suffix + "@dos.local",
                "DevOps", "HQ", null, null, Set.of(Role.ROLE_RESOLVER)));
    }

    @Test
    @DisplayName("Admin lists/searches members, creates member with BCrypt password & audit log, and new member logs in")
    void shouldListCreateAndAuthenticateNewMember() throws Exception {
        String adminToken = jwtTokenProvider.generateAccessToken(admin);

        // 1. List and keyword filter
        mockMvc.perform(get("/api/v1/admin/users")
                        .param("keyword", resolver.getEmail())
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].email", is(resolver.getEmail())))
                .andExpect(jsonPath("$[0].roles", contains("ROLE_RESOLVER")));

        // 2. Create member accepting bare and ROLE_* inputs
        String newEmail = "jordan." + UUID.randomUUID().toString().substring(0, 6) + "@dos.local";
        CreateMemberRequest req = new CreateMemberRequest(
                "Jordan Taylor",
                newEmail,
                Set.of("REQUESTER", "ROLE_RESOLVER"),
                "Platform Engineering"
        );

        MvcResult createResult = mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.member.fullName", is("Jordan Taylor")))
                .andExpect(jsonPath("$.member.email", is(newEmail)))
                .andExpect(jsonPath("$.member.department", is("Platform Engineering")))
                .andExpect(jsonPath("$.member.active", is(true)))
                .andExpect(jsonPath("$.member.roles", containsInAnyOrder("ROLE_REQUESTER", "ROLE_RESOLVER")))
                .andExpect(jsonPath("$.temporaryPassword", not(blankOrNullString())))
                .andReturn();

        JsonNode createdJson = objectMapper.readTree(createResult.getResponse().getContentAsString());
        Long createdUserId = createdJson.path("member").path("id").asLong();
        String tempPassword = createdJson.path("temporaryPassword").asText();
        assertEquals(14, tempPassword.length());

        // 3. Verify BCrypt password persisted and plaintext password NOT stored in audit details
        User savedUser = userRepository.findById(createdUserId).orElseThrow();
        assertTrue(passwordEncoder.matches(tempPassword, savedUser.getPasswordHash()));

        List<AuditLog> createdAudits = auditRepository.findAll().stream()
                .filter(a -> "USER".equals(a.getEntityType())
                        && String.valueOf(createdUserId).equals(a.getEntityId())
                        && "USER_CREATED".equals(a.getAction()))
                .toList();
        assertEquals(1, createdAudits.size());
        assertFalse(createdAudits.get(0).getDetails().contains(tempPassword));

        // 4. Verify new member can authenticate via /api/v1/auth/login with returned temporary password
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", newEmail,
                                "password", tempPassword
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken", not(blankOrNullString())))
                .andExpect(jsonPath("$.user.email", is(newEmail)))
                .andExpect(jsonPath("$.user.roles", containsInAnyOrder("ROLE_REQUESTER", "ROLE_RESOLVER")));
    }

    @Test
    @DisplayName("Admin updates member roles, revokes active sessions immediately, and records USER_ROLES_UPDATED audit")
    void shouldUpdateMemberRolesAndRevokeActiveSessions() throws Exception {
        User target = userRepository.save(new User(
                "target-" + UUID.randomUUID().toString().substring(0, 6),
                passwordEncoder.encode("Password@123"),
                "EMP-TGT-" + UUID.randomUUID().toString().substring(0, 6),
                "Target Member",
                "target-" + UUID.randomUUID().toString().substring(0, 6) + "@dos.local",
                "IT Support", "HQ", null, null,
                Set.of(Role.ROLE_REQUESTER)
        ));

        String adminToken = jwtTokenProvider.generateAccessToken(admin);
        String targetOldJwt = jwtTokenProvider.generateAccessToken(target);

        // Old JWT works before role update
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + targetOldJwt))
                .andExpect(status().isOk());

        UpdateMemberRolesRequest updateReq = new UpdateMemberRolesRequest(Set.of("SUPPORT_AGENT", "ROLE_RESOLVER"));

        mockMvc.perform(put("/api/v1/admin/users/{userId}/roles", target.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id", is(target.getId().intValue())))
                .andExpect(jsonPath("$.roles", containsInAnyOrder("ROLE_SUPPORT_AGENT", "ROLE_RESOLVER")));

        User refreshedTarget = userRepository.findById(target.getId()).orElseThrow();
        assertNotNull(refreshedTarget.getTokenRevokedBefore());

        // Old JWT carrying stale roles is immediately rejected with 401
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + targetOldJwt))
                .andExpect(status().isUnauthorized());

        assertTrue(auditRepository.findAll().stream().anyMatch(a ->
                "USER".equals(a.getEntityType())
                        && String.valueOf(target.getId()).equals(a.getEntityId())
                        && "USER_ROLES_UPDATED".equals(a.getAction())));
    }

    @Test
    @DisplayName("Duplicate email returns 409 Conflict; empty/invalid roles and self-lockout return 400 Bad Request")
    void shouldRejectDuplicatesInvalidRolesAndSelfLockout() throws Exception {
        String adminToken = jwtTokenProvider.generateAccessToken(admin);

        // Duplicate email -> 409 Conflict
        CreateMemberRequest duplicateEmailReq = new CreateMemberRequest(
                "Duplicate Requester",
                requester.getEmail().toUpperCase(),
                Set.of("ROLE_REQUESTER"),
                null
        );
        mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(duplicateEmailReq)))
                .andExpect(status().isConflict());

        // Empty roles on create -> 400 Bad Request
        CreateMemberRequest emptyRolesReq = new CreateMemberRequest(
                "Empty Role User",
                "empty-" + UUID.randomUUID().toString().substring(0, 6) + "@dos.local",
                Set.of(),
                null
        );
        mockMvc.perform(post("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(emptyRolesReq)))
                .andExpect(status().isBadRequest());

        // Invalid role on update -> 400 Bad Request
        UpdateMemberRolesRequest invalidRoleReq = new UpdateMemberRolesRequest(Set.of("SUPER_HACKER"));
        mockMvc.perform(put("/api/v1/admin/users/{userId}/roles", requester.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidRoleReq)))
                .andExpect(status().isBadRequest());

        // Admin removing own ADMINISTRATOR role -> 400 Bad Request
        UpdateMemberRolesRequest selfLockoutReq = new UpdateMemberRolesRequest(Set.of("ROLE_REQUESTER"));
        mockMvc.perform(put("/api/v1/admin/users/{userId}/roles", admin.getId())
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(selfLockoutReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")));
    }

    @Test
    @DisplayName("Non-admin roles (REQUESTER, SUPPORT_AGENT, RESOLVER) receive 403 Forbidden on all member management endpoints")
    void shouldRejectNonAdminAccessWith403() throws Exception {
        CreateMemberRequest createReq = new CreateMemberRequest(
                "Unauthorized Member",
                "unauth-" + UUID.randomUUID().toString().substring(0, 6) + "@dos.local",
                Set.of("ROLE_REQUESTER"),
                null
        );
        UpdateMemberRolesRequest updateReq = new UpdateMemberRolesRequest(Set.of("ROLE_RESOLVER"));

        for (User nonAdmin : List.of(requester, agent, resolver)) {
            String token = jwtTokenProvider.generateAccessToken(nonAdmin);

            mockMvc.perform(get("/api/v1/admin/users")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden());

            mockMvc.perform(post("/api/v1/admin/users")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(createReq)))
                    .andExpect(status().isForbidden());

            mockMvc.perform(put("/api/v1/admin/users/{userId}/roles", requester.getId())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(updateReq)))
                    .andExpect(status().isForbidden());
        }
    }
}
