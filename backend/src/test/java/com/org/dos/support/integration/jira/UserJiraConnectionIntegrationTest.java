package com.org.dos.support.integration.jira;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.jira.client.HttpJiraClient;
import com.org.dos.support.integration.jira.dto.ConnectJiraAccountRequest;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.model.UserJiraConnection;
import com.org.dos.support.integration.jira.repository.UserJiraConnectionRepository;
import com.org.dos.support.integration.jira.security.JiraTokenEncryptionService;
import com.org.dos.support.integration.jira.service.JiraService;
import com.org.dos.support.integration.jira.service.UserJiraConnectionService;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:userjiraconndb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.triage.worker.db-sweep-ms=3600000"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserJiraConnectionIntegrationTest {

    private static WireMockServer wireMockServer;

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private UserRepository userRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private IntegrationLinkRepository linkRepository;
    @Autowired private FailedIntegrationRepository failedRepository;
    @Autowired private UserJiraConnectionRepository connectionRepository;
    @Autowired private JiraTokenEncryptionService encryptionService;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private AuditService auditService;
    @Autowired private IntegrationRetryService retryService;
    @Autowired private PlatformTransactionManager transactionManager;

    private User resolver;
    private User admin;
    private Ticket ticket;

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
        connectionRepository.deleteAll();
        failedRepository.deleteAll();
        linkRepository.deleteAll();
        ticketRepository.deleteAll();
        userRepository.deleteAll();

        resolver = userRepository.save(new User(
                "jira_res_1", "hash", "EMP-JR1", "Jira Resolver", "jira.resolver@dos.local",
                "ENG_CORE", "HQ", "Lead", "123", Set.of(Role.ROLE_RESOLVER)));

        admin = userRepository.save(new User(
                "jira_adm_1", "hash", "EMP-JA1", "Jira Admin", "jira.admin@dos.local",
                "IT_SUPPORT", "HQ", "Exec", "456", Set.of(Role.ROLE_ADMINISTRATOR)));

        ticket = new Ticket(
                "DOS-20261216-8801",
                "Per-user Jira credential test",
                "Verify Basic auth and assignee accountId",
                TicketType.BUG,
                resolver,
                resolver.getEmployeeId(),
                resolver.getFullName(),
                resolver.getEmail(),
                resolver.getDepartment(),
                resolver.getLocation(),
                resolver.getManagerName()
        );
        ticket.setStatus(TicketStatus.IN_PROGRESS);
        ticket.setPriority(TicketPriority.P2);
        ticket.setAssignedUser(resolver);
        ticket.setAssignedUserName(resolver.getFullName());
        ticket = ticketRepository.save(ticket);
    }

    @Test
    @DisplayName("Connects, encrypts token, audits, rejects invalid token, and disconnects cleanly")
    void shouldConnectGetAndDisconnectJiraAccount() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(resolver);

        // 1. Invalid token rejected
        ConnectJiraAccountRequest invalidReq = new ConnectJiraAccountRequest(
                "https://acme.atlassian.net", "jira.resolver@acme.com", "INVALID");
        mockMvc.perform(put("/api/v1/integrations/jira/connection/me")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode", is("JIRA_CREDENTIALS_INVALID")));

        // 2. Valid token connects and encrypts at rest
        ConnectJiraAccountRequest validReq = new ConnectJiraAccountRequest(
                "https://acme.atlassian.net/", "jira.resolver@acme.com", "plain-secret-token-123");
        mockMvc.perform(put("/api/v1/integrations/jira/connection/me")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected", is(true)))
                .andExpect(jsonPath("$.jiraEmail", is("jira.resolver@acme.com")))
                .andExpect(jsonPath("$.jiraSiteUrl", is("https://acme.atlassian.net")))
                .andExpect(jsonPath("$.jiraAccountId", is("mock-jira-acc-jira.resolver-acme.com")));

        UserJiraConnection stored = connectionRepository.findByUserId(resolver.getId()).orElseThrow();
        assertNotEquals("plain-secret-token-123", stored.getApiTokenEnc());
        assertEquals("plain-secret-token-123", encryptionService.decrypt(stored.getApiTokenEnc()));

        // 3. GET /me returns status without exposing token
        String getJson = mockMvc.perform(get("/api/v1/integrations/jira/connection/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected", is(true)))
                .andReturn().getResponse().getContentAsString();
        assertFalse(getJson.contains("plain-secret-token-123"));
        assertFalse(getJson.contains(stored.getApiTokenEnc()));

        // 4. Admin users endpoint includes jiraConnected=true for resolver, false for admin
        String adminToken = jwtTokenProvider.generateAccessToken(admin);
        mockMvc.perform(get("/api/v1/admin/users")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.username=='jira_res_1')].jiraConnected", hasItem(true)))
                .andExpect(jsonPath("$[?(@.username=='jira_res_1')].jiraEmail", hasItem("jira.resolver@acme.com")))
                .andExpect(jsonPath("$[?(@.username=='jira_adm_1')].jiraConnected", hasItem(false)));

        // 5. DELETE /me disconnects
        mockMvc.perform(delete("/api/v1/integrations/jira/connection/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        assertFalse(connectionRepository.existsByUserId(resolver.getId()));
        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "JIRA_ACCOUNT_CONNECTED".equals(a.getAction())));
        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "JIRA_ACCOUNT_DISCONNECTED".equals(a.getAction())));
    }

    @Test
    @DisplayName("Resolver createIssue requires linked account, uses per-user Basic auth, and service-account posts [~accountid:...]")
    void shouldUsePerUserCredentialsForCreateAndServiceAccountForDeadlineNotification() {
        HttpJiraClient liveClient = new HttpJiraClient(
                RestClient.builder().requestFactory(new org.springframework.http.client.SimpleClientHttpRequestFactory()),
                wireMockServer.baseUrl(),
                false,
                "svc@dos.local",
                "svc-token"
        );
        UserJiraConnectionService liveConnService = new UserJiraConnectionService(
                connectionRepository, encryptionService, liveClient, auditService,
                transactionManager, null, wireMockServer.baseUrl());
        JiraService liveJiraService = new JiraService(ticketRepository, linkRepository, liveClient, retryService, auditService);
        ReflectionTestUtils.setField(liveJiraService, "transactionManager", transactionManager);
        ReflectionTestUtils.setField(liveJiraService, "userJiraConnectionService", liveConnService);

        CreateJiraIssueRequest createReq = new CreateJiraIssueRequest("DOS", "Bug", "Per-user auth test");

        // 1. Unlinked resolver fails with JIRA_ACCOUNT_NOT_LINKED
        BusinessException unlinkedEx = assertThrows(BusinessException.class,
                () -> liveJiraService.createOrLinkIssue(ticket.getId(), createReq, resolver));
        assertEquals(ErrorCode.JIRA_ACCOUNT_NOT_LINKED, unlinkedEx.getErrorCode());

        // 2. Link via WireMock /rest/api/2/myself
        String expectedUserAuth = "Basic " + Base64.getEncoder()
                .encodeToString("jira.resolver@acme.com:user-pat-999".getBytes(StandardCharsets.UTF_8));
        wireMockServer.stubFor(WireMock.get(urlEqualTo("/rest/api/2/myself"))
                .withHeader("Authorization", equalTo(expectedUserAuth))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"accountId\":\"acc-777\"}")));

        wireMockServer.stubFor(WireMock.post(urlEqualTo("/rest/api/2/issue"))
                .withHeader("Authorization", equalTo(expectedUserAuth))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"10999\",\"key\":\"DOS-999\"}")));

        var principal = com.org.dos.support.auth.security.UserPrincipal.fromUser(resolver);
        liveConnService.connectMyJiraAccount(principal, new ConnectJiraAccountRequest(
                wireMockServer.baseUrl(), "jira.resolver@acme.com", "user-pat-999"));

        var created = liveJiraService.createOrLinkIssue(ticket.getId(), createReq, resolver);
        assertEquals("DOS-999", created.externalKey());

        wireMockServer.verify(WireMock.postRequestedFor(urlEqualTo("/rest/api/2/issue"))
                .withHeader("Authorization", equalTo(expectedUserAuth))
                .withRequestBody(containing("\"accountId\":\"acc-777\"")));

        // 3. Service-account deadline notification posts [~accountid:acc-777]
        String expectedSvcAuth = "Basic " + Base64.getEncoder()
                .encodeToString("svc@dos.local:svc-token".getBytes(StandardCharsets.UTF_8));
        wireMockServer.stubFor(WireMock.post(urlEqualTo("/rest/api/2/issue/DOS-999/comment"))
                .withHeader("Authorization", equalTo(expectedSvcAuth))
                .willReturn(aResponse().withStatus(201).withBody("{}")));

        liveJiraService.postDeadlineNotification(ticket, "SLA 75% warning");

        wireMockServer.verify(postRequestedFor(urlEqualTo("/rest/api/2/issue/DOS-999/comment"))
                .withHeader("Authorization", equalTo(expectedSvcAuth))
                .withRequestBody(matchingJsonPath("$.body", containing("[~accountid:acc-777]"))));
    }
}
