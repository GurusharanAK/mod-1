package com.org.dos.support.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.integration.ado.client.HttpAzureDevOpsClient;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
import com.org.dos.support.integration.ado.service.AdoService;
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
 * WireMock integration tests for Azure DevOps work item integration.
 * Traceability: FR-23, §8
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AdoIntegrationWireMockTest {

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
                "DOS-20261026-0003",
                "Azure Pipeline Timeout",
                "CI/CD build agent times out after 60 minutes",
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
        ticket.setPriority(TicketPriority.P3);
        ticket = ticketRepository.save(ticket);
    }

    @Test
    @DisplayName("FR-23: Creates linked Azure DevOps work item and saves IntegrationLink")
    void shouldCreateAdoWorkItemViaRest() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(agent);

        CreateAdoWorkItemRequest request = new CreateAdoWorkItemRequest("DOS-Platform", "Bug", "Azure Pipeline Timeout");

        mockMvc.perform(post("/api/v1/integrations/ado/" + ticket.getId() + "/create")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.externalKey", is("ADO-50042")))
                .andExpect(jsonPath("$.syncStatus", is("SYNCHRONIZED")));

        Optional<IntegrationLink> link = linkRepository.findByTicketIdAndSystemType(ticket.getId(), "AZURE_DEVOPS");
        assertTrue(link.isPresent());
        assertEquals("ADO-50042", link.get().getExternalKey());
    }

    @Test
    @DisplayName("FR-23: ADO API failure does NOT block ticket workflow; records dead-letter failure")
    void shouldHandleAdoFailureNonBlockingly() {
        wireMockServer.stubFor(WireMock.post(urlMatching("/.*"))
                .willReturn(aResponse()
                        .withStatus(500)
                        .withBody("{\"error\":\"Internal ADO Error\"}")));

        HttpAzureDevOpsClient realClient = new HttpAzureDevOpsClient(
                RestClient.builder(),
                wireMockServer.baseUrl(),
                false // mock disabled -> tests actual HTTP error handling
        );

        AdoService wireMockAdoService = new AdoService(
                ticketRepository,
                linkRepository,
                realClient,
                retryService
        );

        CreateAdoWorkItemRequest req = new CreateAdoWorkItemRequest("DOS-Platform", "Bug", "Timeout bug");

        var response = wireMockAdoService.createOrLinkWorkItem(ticket.getId(), req, agent);

        assertEquals("FAILED_QUEUED_FOR_RETRY", response.syncStatus());

        var failures = failedRepository.findByIsResolvedFalse(null);
        assertTrue(failures.stream().anyMatch(f -> "AZURE_DEVOPS".equals(f.getSystemType()) && f.getTicket().getId().equals(ticket.getId())));

        Ticket refreshed = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.IN_PROGRESS, refreshed.getStatus());
    }
}
