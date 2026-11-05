package com.org.dos.support.integration;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.integration.git.client.GitIntegrationClient;
import com.org.dos.support.integration.model.FailedIntegration;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
import com.org.dos.support.integration.retry.dto.FailedIntegrationResponse;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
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
 * Tests for the integration dead-letter queue, exponential backoff retries,
 * administrator retry controls, and Git integration stub.
 * Traceability: FR-22, FR-23, FR-24, NFR-07
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class IntegrationRetryServiceTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private FailedIntegrationRepository failedRepository;

    @Autowired
    private IntegrationRetryService retryService;

    @Autowired
    private GitIntegrationClient gitClient;

    private User admin;
    private User agent;
    private Ticket ticket;

    @BeforeEach
    void setUp() {
        admin = userRepository.findByUsername("admin").orElseGet(() ->
                userRepository.save(new User("admin", "hash", "EMP-999", "Admin Dave", "admin@dos.local",
                        "IT", "HQ", "Director", "999", Set.of(Role.ROLE_ADMINISTRATOR))));

        agent = userRepository.findByUsername("agent").orElseGet(() ->
                userRepository.save(new User("agent", "hash", "EMP-200", "Bob", "agent@dos.local",
                        "Support", "HQ", "Mgr", "456", Set.of(Role.ROLE_SUPPORT_AGENT))));

        ticket = new Ticket(
                "DOS-20261026-0004",
                "Dead Letter Queue Ticket",
                "Description for retry test",
                TicketType.BUG,
                agent,
                agent.getEmployeeId(),
                agent.getFullName(),
                agent.getEmail(),
                agent.getDepartment(),
                agent.getLocation(),
                agent.getManagerName()
        );
        ticket.setStatus(TicketStatus.IN_PROGRESS);
        ticket = ticketRepository.save(ticket);
    }

    @Test
    @DisplayName("NFR-07: Records failed integration and executes manual retry")
    void shouldRecordAndManuallyRetryFailedIntegration() {
        FailedIntegration failed = retryService.recordFailure(
                ticket,
                "JIRA",
                "CREATE",
                "{\"summary\":\"test\"}",
                "Connection timed out after 5000ms"
        );

        assertNotNull(failed.getId());
        assertEquals("JIRA", failed.getSystemType());
        assertFalse(failed.isResolved());
        assertEquals(1, failed.getAttemptCount());
        assertNotNull(failed.getNextRetryAt());

        // Perform manual retry
        FailedIntegrationResponse retried = retryService.manualRetry(failed.getId(), admin);
        assertTrue(retried.isResolved());
        assertEquals(2, retried.attemptCount());
    }

    @Test
    @DisplayName("FR-41: Only ADMINISTRATOR can query failed integrations and trigger retries")
    void shouldEnforceAdminRbacOnFailedIntegrationEndpoints() throws Exception {
        FailedIntegration failed = retryService.recordFailure(
                ticket,
                "AZURE_DEVOPS",
                "CREATE",
                "{}",
                "500 Internal Server Error"
        );

        String agentToken = jwtTokenProvider.generateAccessToken(agent);
        String adminToken = jwtTokenProvider.generateAccessToken(admin);

        // Agent should be denied (403)
        mockMvc.perform(get("/api/v1/integrations/failed")
                        .header("Authorization", "Bearer " + agentToken))
                .andExpect(status().isForbidden());

        // Admin should be allowed (200)
        mockMvc.perform(get("/api/v1/integrations/failed")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(greaterThanOrEqualTo(1))))
                .andExpect(jsonPath("$.content[?(@.systemType == 'AZURE_DEVOPS')]", not(empty())));

        // Admin triggers retry
        mockMvc.perform(post("/api/v1/integrations/failed/" + failed.getId() + "/retry")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isResolved", is(true)));
    }

    @Test
    @DisplayName("FR-24: Phase 2 Git integration stub returns associated commits and pull requests")
    void shouldReturnGitAssociationsFromStub() {
        var commits = gitClient.getAssociatedCommits(ticket.getTicketNumber());
        assertNotNull(commits);
        assertFalse(commits.isEmpty());
        assertTrue(commits.get(0).message().contains(ticket.getTicketNumber()));

        var prs = gitClient.getAssociatedPullRequests(ticket.getTicketNumber());
        assertNotNull(prs);
        assertFalse(prs.isEmpty());
        assertEquals("MERGED", prs.get(0).status());
    }
}
