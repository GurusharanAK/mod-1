package com.org.dos.support.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.integration.jira.client.HttpJiraClient;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.service.JiraService;
import com.org.dos.support.integration.model.FailedIntegration;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.util.Optional;
import java.util.Set;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WireMock integration tests for Jira REST issue creation, idempotency headers,
 * and resilient dead-letter failure handling.
 * Traceability: FR-22, NFR-07, §8
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class JiraIntegrationWireMockTest {

    private static WireMockServer wireMockServer;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private IntegrationLinkRepository linkRepository;

    @Autowired
    private FailedIntegrationRepository failedRepository;

    @Autowired
    private IntegrationRetryService retryService;

    private User agent;
    private Ticket ticket;

    @BeforeAll
    static void startWireMock() {
        wireMockServer = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMockServer.start();
        WireMock.configureFor("localhost", wireMockServer.port());
    }

    @AfterAll
    static void stopWireMock() {
        if (wireMockServer != null) {
            wireMockServer.stop();
        }
    }

    @BeforeEach
    void setUp() {
        wireMockServer.resetAll();

        agent = userRepository.findByUsername("agent").orElseGet(() ->
                userRepository.save(new User("agent", "hash", "EMP-200", "Bob", "agent@dos.local",
                        "Support", "HQ", "Mgr", "456", Set.of(Role.ROLE_SUPPORT_AGENT))));

        ticket = new Ticket(
                "DOS-20261026-0002",
                "Frontend Memory Leak on Dashboard",
                "Browser tab crashes after 30 minutes of open dashboard",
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
        ticket.setPriority(TicketPriority.P2);
        ticket = ticketRepository.save(ticket);
    }

    @Test
    @DisplayName("FR-22: Creates linked Jira issue via REST and saves IntegrationLink")
    void shouldCreateJiraIssueViaRest() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(agent);

        CreateJiraIssueRequest request = new CreateJiraIssueRequest("DOS", "Bug", "Dashboard memory leak bug");

        mockMvc.perform(post("/api/v1/integrations/jira/" + ticket.getId() + "/create")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.externalKey", is("DOS-101")))
                .andExpect(jsonPath("$.syncStatus", is("SYNCHRONIZED")));

        Optional<IntegrationLink> link = linkRepository.findByTicketIdAndSystemType(ticket.getId(), "JIRA");
        assertTrue(link.isPresent());
        assertEquals("DOS-101", link.get().getExternalKey());
    }

    @Test
    @DisplayName("FR-22/NFR-07: Jira API failure does NOT fail ticket workflow; records failure in dead-letter queue")
    void shouldHandleJiraFailureNonBlockingly() {
        // Configure WireMock to fail with HTTP 503
        wireMockServer.stubFor(WireMock.post(urlEqualTo("/rest/api/2/issue"))
                .willReturn(aResponse()
                        .withStatus(503)
                        .withBody("{\"error\":\"Service Unavailable\"}")));

        // Use real client pointing at failing WireMock server (mock-enabled = false)
        HttpJiraClient realClient = new HttpJiraClient(
                RestClient.builder(),
                wireMockServer.baseUrl(),
                false // mock disabled -> tests actual HTTP handling
        );

        JiraService wireMockJiraService = new JiraService(
                ticketRepository,
                linkRepository,
                realClient,
                retryService
        );

        CreateJiraIssueRequest req = new CreateJiraIssueRequest("DOS", "Bug", "Failure test");

        // Execute call - must NOT throw exception
        var response = wireMockJiraService.createOrLinkIssue(ticket.getId(), req, agent);

        assertEquals("FAILED_QUEUED_FOR_RETRY", response.syncStatus());

        // Verify dead-letter failure recorded
        var failures = failedRepository.findByIsResolvedFalse(null);
        assertTrue(failures.stream().anyMatch(f -> "JIRA".equals(f.getSystemType()) && f.getTicket().getId().equals(ticket.getId())));

        // Verify ticket itself remains unaffected
        Ticket refreshed = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.IN_PROGRESS, refreshed.getStatus());
    }
}
