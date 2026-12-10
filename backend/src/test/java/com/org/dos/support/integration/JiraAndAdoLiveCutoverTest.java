package com.org.dos.support.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.ado.client.HttpAzureDevOpsClient;
import com.org.dos.support.integration.ado.service.AdoService;
import com.org.dos.support.integration.jira.client.HttpJiraClient;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests covering Jira Cloud nested webhooks, Jira Cloud Basic/Bearer auth headers,
 * and strict numeric Azure DevOps work item ID normalization/validation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@TestPropertySource(properties = {
        "dos.integrations.jira.webhook.secret=test-jira-cutover-secret",
        "dos.integrations.conflict-strategy=LATEST_WINS"
})
class JiraAndAdoLiveCutoverTest {

    private static WireMockServer wireMockServer;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private IntegrationLinkRepository linkRepository;

    @Autowired
    private SystemConfigurationRepository configRepository;

    @Autowired
    private DynamicConfigService dynamicConfigService;

    @Autowired
    private IntegrationRetryService retryService;

    private User resolver;

    @BeforeAll
    static void startWireMock() {
        wireMockServer = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMockServer.start();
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
        configRepository.findByConfigKey("integrations.conflict.strategy").ifPresent(cfg -> {
            cfg.setConfigValue("LATEST_WINS");
            configRepository.save(cfg);
            dynamicConfigService.evict("integrations.conflict.strategy");
        });

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        resolver = userRepository.save(new User(
                "cutover-" + suffix, "hash", "EMP-CO-" + suffix, "Cutover Resolver",
                "cutover-" + suffix + "@dos.local", "Engineering", "HQ", null, null,
                Set.of(Role.ROLE_RESOLVER)));
    }

    private Ticket createTicket(TicketStatus status) {
        String num = "DOS-20261208-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        Ticket t = new Ticket(
                num, "Live Cutover Ticket", "Testing Jira & ADO sync",
                TicketType.BUG, resolver, resolver.getEmployeeId(), resolver.getFullName(),
                resolver.getEmail(), resolver.getDepartment(), resolver.getLocation(), null
        );
        t.setStatus(status);
        t.setPriority(TicketPriority.P2);
        return ticketRepository.saveAndFlush(t);
    }

    @Test
    @DisplayName("JiraWebhookController handles native nested Jira Cloud payload, changelog fallback, legacy flat payload, and 400 on missing fields")
    void shouldHandleNestedAndFlatJiraWebhooks() throws Exception {
        Ticket t1 = createTicket(TicketStatus.IN_PROGRESS);
        String jiraKey = "CLOUD-" + UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        linkRepository.saveAndFlush(new IntegrationLink(t1, "JIRA", "10001", jiraKey, "https://example.atlassian.net/browse/" + jiraKey));

        // 1. Native Jira Cloud nested payload (issue.key + issue.fields.status.name + +0000 timestamp)
        String nestedPayload = """
                {
                  "timestamp": 2524608000000,
                  "issue": {
                    "key": "%s",
                    "fields": {
                      "status": { "name": "Done" },
                      "updated": "2050-01-01T00:00:00.000+0000"
                    }
                  }
                }
                """.formatted(jiraKey);

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Webhook-Secret", "test-jira-cutover-secret")
                        .header("Idempotency-Key", "NESTED-" + jiraKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(nestedPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status", is("processed")))
                .andExpect(jsonPath("$.applied", is(true)));

        assertEquals(TicketStatus.RESOLVED, ticketRepository.findById(t1.getId()).orElseThrow().getStatus());

        // 2. Changelog fallback when issue.fields.status.name omitted
        Ticket t2 = createTicket(TicketStatus.RESOLVED);
        String changelogKey = "CHLG-" + UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        linkRepository.saveAndFlush(new IntegrationLink(t2, "JIRA", "10002", changelogKey, null));

        String changelogPayload = """
                {
                  "issue": {
                    "key": "%s",
                    "fields": {
                      "updated": "2050-01-02T00:00:00.000+0000"
                    }
                  },
                  "changelog": {
                    "items": [
                      { "field": "assignee", "toString": "Bob" },
                      { "field": "status", "toString": "Reopened" }
                    ]
                  }
                }
                """.formatted(changelogKey);

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Webhook-Secret", "test-jira-cutover-secret")
                        .header("Idempotency-Key", "CHLG-" + changelogKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(changelogPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied", is(true)));

        assertEquals(TicketStatus.REOPENED, ticketRepository.findById(t2.getId()).orElseThrow().getStatus());

        // 3. Legacy flat payload still works
        Ticket t3 = createTicket(TicketStatus.IN_PROGRESS);
        String flatKey = "FLAT-" + UUID.randomUUID().toString().substring(0, 5).toUpperCase();
        linkRepository.saveAndFlush(new IntegrationLink(t3, "JIRA", "10003", flatKey, null));

        String flatPayload = """
                {
                  "issueKey": "%s",
                  "status": "Done",
                  "updatedAt": "2050-01-03T00:00:00Z"
                }
                """.formatted(flatKey);

        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Webhook-Secret", "test-jira-cutover-secret")
                        .header("Idempotency-Key", "FLAT-" + flatKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(flatPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applied", is(true)));

        assertEquals(TicketStatus.RESOLVED, ticketRepository.findById(t3.getId()).orElseThrow().getStatus());

        // 4. Missing status -> 400 VALIDATION_FAILED
        mockMvc.perform(post("/api/v1/integrations/jira/webhook")
                        .header("X-Webhook-Secret", "test-jira-cutover-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"issue\":{\"key\":\"" + flatKey + "\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("VALIDATION_FAILED")));
    }

    @Test
    @DisplayName("HttpJiraClient builds Basic Base64 header when username+token provided, passes explicit Basic through, and defaults to Bearer")
    void shouldSendCorrectJiraAuthorizationHeaders() {
        wireMockServer.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/rest/api/2/issue/PROJ-1/comment"))
                .willReturn(aResponse().withStatus(201)));

        Ticket t = createTicket(TicketStatus.IN_PROGRESS);
        IntegrationLink link = new IntegrationLink(t, "JIRA", "101", "PROJ-1", null);

        // Case 1: username + raw API token -> Basic Base64(email:token)
        HttpJiraClient cloudClient = new HttpJiraClient(
                http11RestClientBuilder(), wireMockServer.baseUrl(), false, "ops@dos.local", "atlassian-api-token");
        cloudClient.syncStatus(link, t);

        String expectedBasic = "Basic " + Base64.getEncoder()
                .encodeToString("ops@dos.local:atlassian-api-token".getBytes(StandardCharsets.UTF_8));
        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/PROJ-1/comment"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo(expectedBasic)));

        // Case 2: explicit Basic prefix -> passthrough
        wireMockServer.resetRequests();
        HttpJiraClient explicitBasicClient = new HttpJiraClient(
                http11RestClientBuilder(), wireMockServer.baseUrl(), false, "ignored@dos.local", "basic dXNlcjpwYXNz");
        explicitBasicClient.syncStatus(link, t);
        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/PROJ-1/comment"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Basic dXNlcjpwYXNz")));

        // Case 3: token only -> Bearer <token>
        wireMockServer.resetRequests();
        HttpJiraClient patClient = new HttpJiraClient(
                http11RestClientBuilder(), wireMockServer.baseUrl(), false, "", "dc-pat-token-xyz");
        patClient.syncStatus(link, t);
        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/PROJ-1/comment"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer dc-pat-token-xyz")));
    }

    @Test
    @DisplayName("AdoService normalizes 50042/#50042/ADO-50042 to numeric ID, rejects INVALID-ID with 400, and syncStatus uses numeric ID")
    void shouldNormalizeAndValidateNumericAdoWorkItemIds() {
        HttpAzureDevOpsClient adoClient = new HttpAzureDevOpsClient(
                http11RestClientBuilder(), wireMockServer.baseUrl(), false, "ado-pat");
        AdoService adoService = new AdoService(ticketRepository, linkRepository, adoClient, retryService);

        // Reject non-numeric manual ID
        Ticket badTicket = createTicket(TicketStatus.IN_PROGRESS);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> adoService.linkExistingWorkItem(badTicket.getId(), "INVALID-ID", null, resolver));
        assertEquals(ErrorCode.VALIDATION_FAILED, ex.getErrorCode());

        // Accept "50042", "#50042", "ADO-50042" and store normalized numeric externalId ("50042")
        Ticket t1 = createTicket(TicketStatus.IN_PROGRESS);
        var r1 = adoService.linkExistingWorkItem(t1.getId(), "50042", null, resolver);
        assertEquals("50042", r1.externalId());
        assertEquals("50042", r1.externalKey());

        Ticket t2 = createTicket(TicketStatus.IN_PROGRESS);
        var r2 = adoService.linkExistingWorkItem(t2.getId(), "#50042", null, resolver);
        assertEquals("50042", r2.externalId());
        assertEquals("50042", r2.externalKey());

        Ticket t3 = createTicket(TicketStatus.IN_PROGRESS);
        var r3 = adoService.linkExistingWorkItem(t3.getId(), "ADO-50042", null, resolver);
        assertEquals("50042", r3.externalId());
        assertEquals("ADO-50042", r3.externalKey());

        // syncStatus strips leading ADO- before PATCH and rejects non-numeric before HTTP call
        wireMockServer.stubFor(patch(urlEqualTo("/_apis/wit/workitems/50042?api-version=7.0"))
                .willReturn(aResponse().withStatus(200)));

        IntegrationLink prefixedLink = new IntegrationLink(t3, "AZURE_DEVOPS", "ADO-50042", "ADO-50042", null);
        adoClient.syncStatus(prefixedLink, t3);
        wireMockServer.verify(1, patchRequestedFor(urlEqualTo("/_apis/wit/workitems/50042?api-version=7.0")));

        IntegrationLink invalidLink = new IntegrationLink(badTicket, "AZURE_DEVOPS", "BAD-KEY", "BAD-KEY", null);
        BusinessException syncEx = assertThrows(BusinessException.class, () -> adoClient.syncStatus(invalidLink, badTicket));
        assertEquals(ErrorCode.VALIDATION_FAILED, syncEx.getErrorCode());
    }

    private RestClient.Builder http11RestClientBuilder() {
        return RestClient.builder()
                .requestFactory(new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()));
    }
}
