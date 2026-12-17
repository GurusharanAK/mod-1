package com.org.dos.support.integration.jira.client;

import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.jira.dto.ResolvedJiraCredentials;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.ticket.model.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * REST client communicating with Jira REST API v2/v3.
 * Traceability: FR-22, §8.1, P1 §3.4
 */
@Component
public class HttpJiraClient implements JiraClient {

    private static final Logger log = LoggerFactory.getLogger(HttpJiraClient.class);

    private final RestClient.Builder restClientBuilder;
    private final RestClient restClient;
    private final String baseUrl;
    private final boolean mockEnabled;
    private final String username;
    private final String authToken;

    public HttpJiraClient(
            RestClient.Builder restClientBuilder,
            String baseUrl,
            boolean mockEnabled) {
        this(restClientBuilder, baseUrl, mockEnabled, "", "");
    }

    public HttpJiraClient(
            RestClient.Builder restClientBuilder,
            String baseUrl,
            boolean mockEnabled,
            String authToken) {
        this(restClientBuilder, baseUrl, mockEnabled, "", authToken);
    }

    @Autowired
    public HttpJiraClient(
            RestClient.Builder restClientBuilder,
            @Value("${dos.integrations.jira.base-url:http://localhost:8088/jira}") String baseUrl,
            @Value("${dos.integrations.jira.mock-enabled:true}") boolean mockEnabled,
            @Value("${dos.integrations.jira.username:}") String username,
            @Value("${dos.integrations.jira.auth-token:}") String authToken) {
        this.baseUrl = baseUrl;
        this.mockEnabled = mockEnabled;
        this.username = username != null ? username.trim() : "";
        this.authToken = authToken != null ? authToken.trim() : "";
        this.restClientBuilder = restClientBuilder;
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public String verifyUserCredentials(String siteUrl, String email, String apiToken) {
        if (email == null || email.isBlank() || apiToken == null || apiToken.isBlank()) {
            throw new BusinessException(ErrorCode.JIRA_CREDENTIALS_INVALID, "Invalid Jira email or API token");
        }
        if (mockEnabled) {
            if ("INVALID".equalsIgnoreCase(apiToken.trim())) {
                throw new BusinessException(ErrorCode.JIRA_CREDENTIALS_INVALID, "Invalid Jira email or API token");
            }
            String sanitized = email.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "-");
            return "mock-jira-acc-" + sanitized;
        }

        String effectiveSiteUrl = (siteUrl != null && !siteUrl.isBlank()) ? siteUrl.trim() : baseUrl;
        try {
            RestClient client = restClientBuilder.clone().baseUrl(effectiveSiteUrl).build();
            Map<?, ?> me = client.get()
                    .uri("/rest/api/2/myself")
                    .header(HttpHeaders.AUTHORIZATION, basicAuthHeader(email.trim(), apiToken.trim()))
                    .retrieve()
                    .body(Map.class);
            if (me == null) {
                throw new BusinessException(ErrorCode.JIRA_CREDENTIALS_INVALID, "Invalid Jira email or API token");
            }
            Object accountId = me.get("accountId");
            if (accountId == null || String.valueOf(accountId).isBlank()) {
                accountId = me.get("name");
            }
            if (accountId == null || String.valueOf(accountId).isBlank()) {
                accountId = me.get("key");
            }
            if (accountId == null || String.valueOf(accountId).isBlank()) {
                throw new BusinessException(ErrorCode.JIRA_CREDENTIALS_INVALID,
                        "Jira /myself response did not include an accountId");
            }
            return String.valueOf(accountId).trim();
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Jira credential verification failed for email [{}] at [{}]: {}",
                    email, effectiveSiteUrl, ex.getMessage());
            throw new BusinessException(ErrorCode.JIRA_CREDENTIALS_INVALID, "Invalid Jira email or API token");
        }
    }

    @Override
    public JiraIssueResponse createIssue(Ticket ticket, CreateJiraIssueRequest request, String idempotencyKey) {
        return createIssue(ticket, request, idempotencyKey, null, null);
    }

    @Override
    public JiraIssueResponse createIssue(
            Ticket ticket,
            CreateJiraIssueRequest request,
            String idempotencyKey,
            ResolvedJiraCredentials userCreds,
            String assigneeAccountId) {
        String projectKey = request.projectKey() != null ? request.projectKey() : "DOS";
        String issueType = request.issueType() != null ? request.issueType() : "Bug";
        String summary = request.summary() != null ? request.summary() : ticket.getTitle();
        String targetBaseUrl = (userCreds != null && userCreds.siteUrl() != null && !userCreds.siteUrl().isBlank())
                ? userCreds.siteUrl()
                : baseUrl;

        log.info("Creating Jira issue for ticket [{}] in project [{}] (IdempotencyKey: {})",
                ticket.getTicketNumber(), projectKey, idempotencyKey);

        if (mockEnabled) {
            String issueKey = projectKey + "-101";
            String issueId = "10023";
            String issueUrl = targetBaseUrl + "/browse/" + issueKey;
            log.info("Mock Jira enabled: returning simulated Jira issue [{}]", issueKey);
            return new JiraIssueResponse(issueId, issueKey, issueUrl, "SYNCHRONIZED");
        }

        try {
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("project", Map.of("key", projectKey));
            fields.put("summary", summary);
            fields.put("description", ticket.getDescription());
            fields.put("issuetype", Map.of("name", issueType));
            if (assigneeAccountId != null && !assigneeAccountId.isBlank()) {
                fields.put("assignee", Map.of("accountId", assigneeAccountId));
            }

            RestClient client = (userCreds != null && userCreds.siteUrl() != null && !userCreds.siteUrl().isBlank())
                    ? restClientBuilder.clone().baseUrl(userCreds.siteUrl()).build()
                    : restClient;

            RestClient.RequestBodySpec req = client.post()
                    .uri("/rest/api/2/issue")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", idempotencyKey);
            applyAuth(req, userCreds);

            Map<?, ?> response = req.body(Map.of("fields", fields)).retrieve().body(Map.class);

            String id = response != null && response.containsKey("id") ? String.valueOf(response.get("id")) : "10023";
            String key = response != null && response.containsKey("key") ? String.valueOf(response.get("key")) : projectKey + "-101";
            String url = targetBaseUrl + "/browse/" + key;

            return new JiraIssueResponse(id, key, url, "SYNCHRONIZED");
        } catch (Exception ex) {
            log.error("Failed to create Jira issue for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new RuntimeException("Jira API error: " + ex.getMessage(), ex);
        }
    }

    @Override
    public void postComment(String issueKey, String body, ResolvedJiraCredentials userCreds) {
        if (mockEnabled || issueKey == null || issueKey.isBlank() || body == null || body.isBlank()) {
            log.debug("Mock/skipped Jira comment on [{}]", issueKey);
            return;
        }
        try {
            RestClient client = (userCreds != null && userCreds.siteUrl() != null && !userCreds.siteUrl().isBlank())
                    ? restClientBuilder.clone().baseUrl(userCreds.siteUrl()).build()
                    : restClient;
            RestClient.RequestBodySpec req = client.post()
                    .uri("/rest/api/2/issue/{key}/comment", issueKey)
                    .contentType(MediaType.APPLICATION_JSON);
            applyAuth(req, userCreds);
            req.body(Map.of("body", body))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("Failed to post Jira comment to [{}]: {}", issueKey, ex.getMessage());
            throw new RuntimeException("Jira comment error: " + ex.getMessage(), ex);
        }
    }

    @Override
    public void postDeadlineNotification(String issueKey, String assigneeAccountId, String message) {
        if (mockEnabled || issueKey == null || issueKey.isBlank()) {
            log.debug("Mock/skipped Jira SLA deadline notification for [{}]", issueKey);
            return;
        }
        String mention = (assigneeAccountId != null && !assigneeAccountId.isBlank())
                ? "[~accountid:" + assigneeAccountId + "] "
                : "";
        postComment(issueKey, mention + (message != null ? message : ""), null);
    }

    @Override
    public void postDepartmentTicketNotification(String issueKey, List<String> resolverAccountIds, String message) {
        if (mockEnabled || issueKey == null || issueKey.isBlank()) {
            log.debug("Mock/skipped Jira department ticket notification for [{}]", issueKey);
            return;
        }
        Set<String> uniqueIds = new LinkedHashSet<>();
        if (resolverAccountIds != null) {
            for (String accountId : resolverAccountIds) {
                if (accountId != null && !accountId.isBlank()) {
                    uniqueIds.add(accountId.trim());
                }
            }
        }
        String mentions = uniqueIds.stream()
                .map(id -> "[~accountid:" + id + "]")
                .collect(Collectors.joining(" "));
        String safeMessage = message != null ? message : "";
        String body = mentions.isBlank()
                ? safeMessage
                : (safeMessage.isBlank() ? mentions : mentions + " " + safeMessage);
        postComment(issueKey, body, null);
    }

    @Override
    public void syncStatus(IntegrationLink link, Ticket ticket) {
        if (mockEnabled || link == null || ticket == null) {
            log.debug("Mock/skipped outbound Jira status sync for [{}]",
                    link != null ? link.getExternalKey() : "null");
            return;
        }
        try {
            RestClient.RequestBodySpec req = restClient.post()
                    .uri("/rest/api/2/issue/{key}/comment", link.getExternalKey())
                    .contentType(MediaType.APPLICATION_JSON);
            applyAuth(req);
            req.body(Map.of("body", "DOS ticket " + ticket.getTicketNumber()
                            + " status updated to " + ticket.getStatus().name()))
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception ex) {
            log.warn("Outbound Jira status sync failed for [{}]: {}", link.getExternalKey(), ex.getMessage());
            throw new RuntimeException("Jira sync error: " + ex.getMessage(), ex);
        }
    }

    private void applyAuth(RestClient.RequestBodySpec req) {
        applyAuth(req, null);
    }

    private void applyAuth(RestClient.RequestBodySpec req, ResolvedJiraCredentials userCreds) {
        if (userCreds != null && userCreds.email() != null && userCreds.apiToken() != null) {
            req.header(HttpHeaders.AUTHORIZATION, basicAuthHeader(userCreds.email(), userCreds.apiToken()));
            return;
        }
        if (authToken.isBlank()) {
            return;
        }
        String lower = authToken.toLowerCase(Locale.ROOT);
        if (lower.startsWith("basic ")) {
            req.header(HttpHeaders.AUTHORIZATION, "Basic " + authToken.substring(6).trim());
        } else if (lower.startsWith("bearer ")) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + authToken.substring(7).trim());
        } else if (!username.isBlank()) {
            req.header(HttpHeaders.AUTHORIZATION, basicAuthHeader(username, authToken));
        } else {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + authToken);
        }
    }

    private String basicAuthHeader(String user, String token) {
        String encoded = Base64.getEncoder()
                .encodeToString((user + ":" + token).getBytes(StandardCharsets.UTF_8));
        return "Basic " + encoded;
    }
}
