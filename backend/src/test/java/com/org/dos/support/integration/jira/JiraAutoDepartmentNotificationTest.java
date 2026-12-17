package com.org.dos.support.integration.jira;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.org.dos.support.admin.model.SystemConfiguration;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.integration.assignment.dto.AcceptTicketRequest;
import com.org.dos.support.integration.assignment.service.AssignmentService;
import com.org.dos.support.integration.jira.client.HttpJiraClient;
import com.org.dos.support.integration.jira.client.JiraClient;
import com.org.dos.support.integration.jira.model.UserJiraConnection;
import com.org.dos.support.integration.jira.repository.UserJiraConnectionRepository;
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
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.service.TriageService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:jiraautonotifydb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.triage.worker.db-sweep-ms=3600000"
})
@ActiveProfiles("test")
class JiraAutoDepartmentNotificationTest {

    private static WireMockServer wireMockServer;

    @Autowired private JiraService jiraService;
    @Autowired private JiraClient originalJiraClient;
    @Autowired private TriageService triageService;
    @Autowired private AssignmentService assignmentService;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private UserJiraConnectionRepository connectionRepository;
    @Autowired private IntegrationLinkRepository linkRepository;
    @Autowired private FailedIntegrationRepository failedRepository;
    @Autowired private IntegrationRetryService retryService;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private SystemConfigurationRepository configRepository;
    @Autowired private DynamicConfigService dynamicConfigService;

    private User requester;
    private User agent;
    private User engResolver1;
    private User engResolver2;
    private User hrResolver1;
    private Department engDept;
    private Department hrDept;
    private HttpJiraClient liveClient;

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
        liveClient = new HttpJiraClient(
                RestClient.builder().requestFactory(new SimpleClientHttpRequestFactory()),
                wireMockServer.baseUrl(),
                false,
                "svc-jira@dos.local",
                "svc-secret-token"
        );
        ReflectionTestUtils.setField(jiraService, "jiraClient", liveClient);
        ReflectionTestUtils.setField(retryService, "jiraClient", liveClient);

        setConfig("jira.auto-notify-on-department-route", "true", "BOOLEAN");
        setConfig("jira.default-project-key", "SUP", "STRING");

        engDept = departmentRepository.findByCodeIgnoreCase("ENG_CORE")
                .orElseGet(() -> departmentRepository.save(
                        new Department("ENG_CORE", "Engineering / Platform Core", "Core bugs")));
        engDept.setJiraProjectKey("ENGJ");
        engDept = departmentRepository.save(engDept);

        hrDept = departmentRepository.findByCodeIgnoreCase("HR_OPS")
                .orElseGet(() -> departmentRepository.save(
                        new Department("HR_OPS", "HR Operations", "HR and staffing")));
        hrDept.setJiraProjectKey(null);
        hrDept = departmentRepository.save(hrDept);

        requester = ensureUser("jira_auto_req", "EMP-JA-1", "ENG_CORE", Set.of(Role.ROLE_REQUESTER));
        agent = ensureUser("jira_auto_agent", "EMP-JA-2", "IT_SUPPORT", Set.of(Role.ROLE_SUPPORT_AGENT));
        engResolver1 = ensureUser("jira_eng_res_1", "EMP-JA-3", "ENG_CORE", Set.of(Role.ROLE_RESOLVER));
        engResolver2 = ensureUser("jira_eng_res_2", "EMP-JA-4", "ENG_CORE", Set.of(Role.ROLE_RESOLVER));
        hrResolver1 = ensureUser("jira_hr_res_1", "EMP-JA-5", "HR_OPS", Set.of(Role.ROLE_RESOLVER));

        linkJiraAccount(engResolver1.getId(), "eng1@dos.local", "acc-eng-101");
        linkJiraAccount(engResolver2.getId(), "eng2@dos.local", "acc-eng-102");
        linkJiraAccount(hrResolver1.getId(), "hr1@dos.local", "acc-hr-201");
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(jiraService, "jiraClient", originalJiraClient);
        ReflectionTestUtils.setField(retryService, "jiraClient", originalJiraClient);
    }

    @Test
    @DisplayName("Routing ticket auto-creates Jira issue via service account and mentions all linked department resolvers")
    void shouldAutoCreateJiraIssueWithDepartmentProjectKeyAndMentionAllLinkedResolvers() {
        String expectedSvcAuth = "Basic " + Base64.getEncoder().encodeToString(
                "svc-jira@dos.local:svc-secret-token".getBytes(StandardCharsets.UTF_8));

        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue"))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"55001\",\"key\":\"ENGJ-101\"}")));

        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue/ENGJ-101/comment"))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"c-1\"}")));

        String ticketNumber = "DOS-JA-" + UUID.randomUUID().toString().substring(0, 8);
        Ticket ticket = new Ticket(
                ticketNumber,
                "Application API NullPointerException crash in Java microservice",
                "Checkout endpoint throws unhandled exception in backend microservice",
                TicketType.BUG,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                "ENG_CORE",
                "HQ",
                null
        );
        ticket.setStatus(TicketStatus.SUBMITTED);
        ticket = ticketRepository.save(ticket);

        triageService.processTicketTriage(ticket.getId());

        IntegrationLink link = linkRepository.findByTicketIdAndSystemType(ticket.getId(), "JIRA")
                .orElseThrow(() -> new AssertionError("Expected auto-created JIRA IntegrationLink"));
        assertEquals("ENGJ-101", link.getExternalKey());
        assertEquals("55001", link.getExternalId());

        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "JIRA_ISSUE_AUTO_CREATED".equals(a.getAction())
                        && ticketNumber.equals(a.getEntityId())));

        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue"))
                .withHeader("Authorization", equalTo(expectedSvcAuth))
                .withRequestBody(matchingJsonPath("$.fields.project.key", equalTo("ENGJ"))));

        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/ENGJ-101/comment"))
                .withHeader("Authorization", equalTo(expectedSvcAuth))
                .withRequestBody(containing("[~accountid:acc-eng-101]"))
                .withRequestBody(containing("[~accountid:acc-eng-102]"))
                .withRequestBody(notMatching(".*acc-hr-201.*"))
                .withRequestBody(containing(ticketNumber)));

        // Ownership accept posts a service-account comment mentioning the accepting resolver
        Ticket updatedTicket = ticketRepository.findById(ticket.getId()).orElseThrow();
        if (updatedTicket.getStatus() == TicketStatus.ASSIGNMENT_PENDING
                || updatedTicket.getStatus() == TicketStatus.ASSIGNED) {
            assignmentService.acceptTicket(
                    updatedTicket.getId(),
                    new AcceptTicketRequest(updatedTicket.getVersion(), "Taking ownership"),
                    null,
                    UserPrincipal.fromUser(engResolver1)
            );
            wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/ENGJ-101/comment"))
                    .withRequestBody(containing("ownership accepted"))
                    .withRequestBody(containing("[~accountid:acc-eng-101]")));
        }
    }

    @Test
    @DisplayName("Department override reuses existing Jira link without creating a duplicate and mentions new department")
    void shouldReuseExistingJiraIssueOnDepartmentOverrideAndUseDefaultProjectFallback() {
        // Initial creation in HR_OPS where jiraProjectKey is null -> uses default "SUP"
        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue"))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"66001\",\"key\":\"SUP-202\"}")));

        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue/SUP-202/comment"))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"c-2\"}")));

        String ticketNumber = "DOS-JA-" + UUID.randomUUID().toString().substring(0, 8);
        Ticket ticket = new Ticket(
                ticketNumber,
                "Need policy exception review",
                "Clarify cross-department onboarding access policy",
                TicketType.REQUEST,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                "ENG_CORE",
                "HQ",
                null
        );
        ticket.setStatus(TicketStatus.ASSIGNMENT_PENDING);
        ticket.setDepartmentId(hrDept.getId());
        ticket.setAssignedTeam(hrDept.getName());
        ticket.setPriority(TicketPriority.P3);
        ticket = ticketRepository.save(ticket);

        jiraService.notifyDepartmentOnTicketRouted(ticket.getId());

        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue"))
                .withRequestBody(matchingJsonPath("$.fields.project.key", equalTo("SUP"))));
        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/SUP-202/comment"))
                .withRequestBody(containing("[~accountid:acc-hr-201]")));

        // Override department to ENG_CORE -> reuses SUP-202 (still only 1 POST /issue) and mentions ENG resolvers
        triageService.overrideTriage(
                ticket.getId(),
                new ManualTriageOverrideRequest(
                        engDept.getId(),
                        TicketPriority.P2,
                        "Platform",
                        "Core API",
                        "Actually requires core engineering team",
                        TicketType.BUG
                ),
                agent
        );

        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue")));
        wireMockServer.verify(2, postRequestedFor(urlEqualTo("/rest/api/2/issue/SUP-202/comment")));
        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/SUP-202/comment"))
                .withRequestBody(containing("re-routed to department"))
                .withRequestBody(containing("[~accountid:acc-eng-101]"))
                .withRequestBody(containing("[~accountid:acc-eng-102]")));
    }

    @Test
    @DisplayName("Jira 503 outage does not fail AI triage and records retryable failed_integrations row")
    void shouldNotBlockTriageWhenJiraReturns503AndShouldRecordRetry() {
        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue"))
                .willReturn(aResponse().withStatus(503).withBody("Jira temporarily unavailable")));

        String ticketNumber = "DOS-JA-" + UUID.randomUUID().toString().substring(0, 8);
        Ticket ticket = new Ticket(
                ticketNumber,
                "Critical API gateway 502 outage in production",
                "All microservices failing health checks across production cluster",
                TicketType.INCIDENT,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                "ENG_CORE",
                "HQ",
                null
        );
        ticket.setStatus(TicketStatus.SUBMITTED);
        ticket = ticketRepository.save(ticket);

        var triageResult = triageService.processTicketTriage(ticket.getId());
        assertNotNull(triageResult);

        Ticket afterTriage = ticketRepository.findById(ticket.getId()).orElseThrow();
        assertEquals(TicketStatus.ASSIGNMENT_PENDING, afterTriage.getStatus());
        assertTrue(linkRepository.findByTicketIdAndSystemType(ticket.getId(), "JIRA").isEmpty());

        final Long tid = ticket.getId();
        List<FailedIntegration> failures = failedRepository.findAll().stream()
                .filter(f -> f.getTicket() != null && tid.equals(f.getTicket().getId())
                        && "JIRA".equals(f.getSystemType())
                        && "AUTO_CREATE_AND_NOTIFY".equals(f.getOperation()))
                .toList();
        assertEquals(1, failures.size());
    }

    @Test
    @DisplayName("Disabling jira.auto-notify-on-department-route skips all outbound Jira calls")
    void shouldSkipJiraCallsWhenAutoNotifyConfigIsFalse() {
        setConfig("jira.auto-notify-on-department-route", "false", "BOOLEAN");

        String ticketNumber = "DOS-JA-" + UUID.randomUUID().toString().substring(0, 8);
        Ticket ticket = new Ticket(
                ticketNumber,
                "Microservice crash in staging",
                "StackOverflowError in staging worker",
                TicketType.BUG,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                "ENG_CORE",
                "HQ",
                null
        );
        ticket.setStatus(TicketStatus.SUBMITTED);
        ticket = ticketRepository.save(ticket);

        triageService.processTicketTriage(ticket.getId());

        wireMockServer.verify(0, postRequestedFor(urlMatching("/rest/api/2/.*")));
        assertTrue(linkRepository.findByTicketIdAndSystemType(ticket.getId(), "JIRA").isEmpty());
    }

    @Test
    @DisplayName("Retrying DEPARTMENT_NOTIFY posts mention comment without duplicating Jira issue, and retrying AUTO_CREATE_AND_NOTIFY creates + mentions")
    void shouldRetryDepartmentNotifyWithoutDuplicateIssueAndAutoCreateNotifyWithMentions() {
        // 1. Existing Jira issue created, but comment post returns 503 -> records DEPARTMENT_NOTIFY
        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue"))
                .willReturn(aResponse().withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"77001\",\"key\":\"ENGJ-701\"}")));
        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue/ENGJ-701/comment"))
                .willReturn(aResponse().withStatus(503).withBody("Comment endpoint busy")));

        String tNum1 = "DOS-JA-" + UUID.randomUUID().toString().substring(0, 8);
        Ticket t1 = new Ticket(
                tNum1, "API gateway NPE", "Unhandled exception in backend API",
                TicketType.BUG, requester, requester.getEmployeeId(), requester.getFullName(),
                requester.getEmail(), "ENG_CORE", "HQ", null);
        t1.setStatus(TicketStatus.ASSIGNMENT_PENDING);
        t1.setDepartmentId(engDept.getId());
        t1.setAssignedTeam(engDept.getName());
        t1.setPriority(TicketPriority.P2);
        t1 = ticketRepository.save(t1);

        jiraService.notifyDepartmentOnTicketRouted(t1.getId());

        final Long tid1 = t1.getId();
        FailedIntegration deptNotifyFailure = failedRepository.findAll().stream()
                .filter(f -> f.getTicket() != null && tid1.equals(f.getTicket().getId())
                        && "JIRA".equals(f.getSystemType())
                        && "DEPARTMENT_NOTIFY".equals(f.getOperation()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected DEPARTMENT_NOTIFY failure"));

        // Swap stub to 201 and reset request count; retry must NOT call POST /issue again
        wireMockServer.resetRequests();
        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue/ENGJ-701/comment"))
                .willReturn(aResponse().withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"c-701\"}")));

        retryService.manualRetry(deptNotifyFailure.getId(), agent);

        wireMockServer.verify(0, postRequestedFor(urlEqualTo("/rest/api/2/issue")));
        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/ENGJ-701/comment"))
                .withRequestBody(containing("[~accountid:acc-eng-101]"))
                .withRequestBody(containing("[~accountid:acc-eng-102]")));
        assertTrue(failedRepository.findById(deptNotifyFailure.getId()).orElseThrow().isResolved());

        // 2. Retry AUTO_CREATE_AND_NOTIFY -> creates ENGJ-702, saves IntegrationLink, and posts mentions
        wireMockServer.resetRequests();
        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue"))
                .willReturn(aResponse().withStatus(503).withBody("Jira create offline")));

        String tNum2 = "DOS-JA-" + UUID.randomUUID().toString().substring(0, 8);
        Ticket t2 = new Ticket(
                tNum2, "Microservice crash", "API NullPointerException on checkout",
                TicketType.BUG, requester, requester.getEmployeeId(), requester.getFullName(),
                requester.getEmail(), "ENG_CORE", "HQ", null);
        t2.setStatus(TicketStatus.ASSIGNMENT_PENDING);
        t2.setDepartmentId(engDept.getId());
        t2.setAssignedTeam(engDept.getName());
        t2.setPriority(TicketPriority.P2);
        t2 = ticketRepository.save(t2);

        jiraService.notifyDepartmentOnTicketRouted(t2.getId());

        final Long tid2 = t2.getId();
        FailedIntegration autoCreateFailure = failedRepository.findAll().stream()
                .filter(f -> f.getTicket() != null && tid2.equals(f.getTicket().getId())
                        && "JIRA".equals(f.getSystemType())
                        && "AUTO_CREATE_AND_NOTIFY".equals(f.getOperation()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected AUTO_CREATE_AND_NOTIFY failure"));

        wireMockServer.resetRequests();
        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue"))
                .willReturn(aResponse().withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"77002\",\"key\":\"ENGJ-702\"}")));
        wireMockServer.stubFor(post(urlEqualTo("/rest/api/2/issue/ENGJ-702/comment"))
                .willReturn(aResponse().withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"id\":\"c-702\"}")));

        retryService.manualRetry(autoCreateFailure.getId(), agent);

        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue"))
                .withRequestBody(matchingJsonPath("$.fields.project.key", equalTo("ENGJ"))));
        wireMockServer.verify(1, postRequestedFor(urlEqualTo("/rest/api/2/issue/ENGJ-702/comment"))
                .withRequestBody(containing("[~accountid:acc-eng-101]"))
                .withRequestBody(containing("[~accountid:acc-eng-102]")));
        assertEquals("ENGJ-702", linkRepository.findByTicketIdAndSystemType(tid2, "JIRA")
                .orElseThrow().getExternalKey());
        assertTrue(failedRepository.findById(autoCreateFailure.getId()).orElseThrow().isResolved());
    }

    private User ensureUser(String username, String empId, String deptCode, Set<Role> roles) {
        return userRepository.findByUsername(username).orElseGet(() -> userRepository.save(
                new User(username, "hash", empId, username, username + "@dos.local",
                        deptCode, "HQ", null, null, roles)));
    }

    private void linkJiraAccount(Long userId, String email, String accountId) {
        connectionRepository.findByUserId(userId).ifPresentOrElse(
                existing -> {
                    existing.setJiraSiteUrl(wireMockServer.baseUrl());
                    existing.setJiraEmail(email);
                    existing.setJiraAccountId(accountId);
                    existing.setApiTokenEnc("enc-dummy");
                    connectionRepository.save(existing);
                },
                () -> connectionRepository.save(
                        new UserJiraConnection(userId, wireMockServer.baseUrl(), email, accountId, "enc-dummy"))
        );
    }

    private void setConfig(String key, String value, String type) {
        configRepository.findByConfigKey(key).ifPresentOrElse(
                cfg -> {
                    cfg.setConfigValue(value);
                    configRepository.save(cfg);
                },
                () -> configRepository.save(
                        new SystemConfiguration(key, value, type, "Test config " + key, "TEST"))
        );
        dynamicConfigService.evict(key);
    }
}
