package com.org.dos.support.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.audit.dto.AuditVerificationResponse;
import com.org.dos.support.audit.model.AuditLog;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.audit.service.AuditHashChainService;
import com.org.dos.support.audit.service.AuditService;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for cryptographic SHA-256 hash chaining, tamper detection,
 * and administrator audit verification endpoints.
 * Traceability: FR-26, NFR-06, §7
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AuditHashChainIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private AuditLogRepository auditRepository;

    @Autowired
    private AuditService auditService;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    private User admin;
    private User agent;

    @BeforeEach
    void setUp() {
        admin = userRepository.findByUsername("admin").orElseGet(() ->
                userRepository.save(new User("admin", "hash", "EMP-999", "Admin Dave", "admin@dos.local",
                        "IT", "HQ", "Director", "999", Set.of(Role.ROLE_ADMINISTRATOR))));

        agent = userRepository.findByUsername("agent").orElseGet(() ->
                userRepository.save(new User("agent", "hash", "EMP-200", "Bob", "agent@dos.local",
                        "Support", "HQ", "Mgr", "456", Set.of(Role.ROLE_SUPPORT_AGENT))));
    }

    @Test
    @DisplayName("NFR-06: Verifies SHA-256 hash chaining links sequentially across entries")
    void shouldBuildValidCryptographicHashChain() {
        // Log sequential events
        AuditLog e1 = auditService.logEvent("TICKET", "DOS-001", "CREATE", "requester", "USER", "ROLE_REQUESTER", "{\"title\":\"VPN Down\"}");
        AuditLog e2 = auditService.logEvent("TICKET", "DOS-001", "TRIAGE", "ai-service", "SERVICE", "SYSTEM", "{\"dept\":\"IT_SUPPORT\"}");
        AuditLog e3 = auditService.logEvent("TICKET", "DOS-001", "STATUS_CHANGE", "agent", "USER", "ROLE_SUPPORT_AGENT", "{\"status\":\"ASSIGNED\"}");

        assertEquals(AuditHashChainService.GENESIS_HASH, e1.getPreviousHash());
        assertEquals(e1.getCurrentHash(), e2.getPreviousHash());
        assertEquals(e2.getCurrentHash(), e3.getPreviousHash());

        AuditVerificationResponse verification = auditService.verifyChainIntegrity();
        assertTrue(verification.isChainValid());
        assertTrue(verification.verifiedEntries() >= 3);
        assertNull(verification.brokenAtId());
    }

    @Test
    @DisplayName("NFR-06: Tampering with audit record content breaks hash verification and pinpoints affected ID")
    void shouldDetectAuditTampering() {
        AuditLog e1 = auditService.logEvent("TICKET", "DOS-002", "CREATE", "requester", "USER", "ROLE_REQUESTER", "{\"title\":\"First\"}");
        AuditLog e2 = auditService.logEvent("TICKET", "DOS-002", "UPDATE", "agent", "USER", "ROLE_SUPPORT_AGENT", "{\"title\":\"Second\"}");

        // Tamper with e1 in the database (simulating out-of-band malicious modification bypassing @Immutable)
        entityManager.flush();
        jdbcTemplate.update(
                "UPDATE audit_log SET current_hash = ? WHERE id = ?",
                "baaaaaad00000000000000000000000000000000000000000000000000000000",
                e1.getId()
        );
        entityManager.clear();

        AuditVerificationResponse verification = auditService.verifyChainIntegrity();
        assertFalse(verification.isChainValid());
        assertEquals(e1.getId(), verification.brokenAtId());
        assertTrue(verification.message().contains("tampering detected") || verification.message().contains("mismatch"));
    }

    @Test
    @DisplayName("NFR-06: Deleting an intermediate audit record breaks chain continuity and pinpoints broken link ID")
    void shouldDetectAuditRecordDeletion() {
        AuditLog e1 = auditService.logEvent("TICKET", "DOS-DEL-01", "CREATE", "requester", "USER", "ROLE_REQUESTER", "{\"title\":\"E1\"}");
        AuditLog e2 = auditService.logEvent("TICKET", "DOS-DEL-01", "UPDATE", "agent", "USER", "ROLE_SUPPORT_AGENT", "{\"title\":\"E2\"}");
        AuditLog e3 = auditService.logEvent("TICKET", "DOS-DEL-01", "RESOLVE", "resolver", "USER", "ROLE_RESOLVER", "{\"title\":\"E3\"}");

        // Delete intermediate entry e2
        auditRepository.deleteById(e2.getId());
        auditRepository.flush();

        AuditVerificationResponse verification = auditService.verifyChainIntegrity();
        assertFalse(verification.isChainValid(), "Chain must be invalid after intermediate record deletion");
        assertEquals(e3.getId(), verification.brokenAtId(), "Chain break must be detected at e3 because its previousHash pointed to deleted e2");
        assertTrue(verification.message().contains("previous hash mismatch") || verification.message().contains("broken"));
    }

    @Test
    @DisplayName("FR-26/FR-41: Only ADMINISTRATOR can trigger audit chain verification (POST /api/v1/admin/audit-logs/verify)")
    void shouldEnforceAdminRbacOnVerificationEndpoint() throws Exception {
        String adminToken = jwtTokenProvider.generateAccessToken(admin);
        String agentToken = jwtTokenProvider.generateAccessToken(agent);

        // Agent rejected with 403
        mockMvc.perform(post("/api/v1/admin/audit-logs/verify")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isForbidden());

        // Admin allowed with 200
        mockMvc.perform(post("/api/v1/admin/audit-logs/verify")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isChainValid", is(true)))
                .andExpect(jsonPath("$.verifiedEntries", greaterThanOrEqualTo(0)));
    }

    @Test
    @DisplayName("FR-26: Query audit logs with pagination and entity filter")
    void shouldQueryAuditLogs() throws Exception {
        String adminToken = jwtTokenProvider.generateAccessToken(admin);

        auditService.logEvent("CONFIG", "ai.threshold", "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"val\":\"0.80\"}");

        mockMvc.perform(get("/api/v1/admin/audit-logs")
                        .param("entityType", "CONFIG")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", not(empty())))
                .andExpect(jsonPath("$.content[0].entityType", is("CONFIG")));
    }
}
