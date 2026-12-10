package com.org.dos.support.integration.jira.client;

import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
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
import java.util.Locale;
import java.util.Map;

/**
 * REST client communicating with Jira REST API v2/v3.
 * Traceability: FR-22, §8.1, P1 §3.4
 */
@Component
public class HttpJiraClient implements JiraClient {

    private static final Logger log = LoggerFactory.getLogger(HttpJiraClient.class);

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
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public JiraIssueResponse createIssue(Ticket ticket, CreateJiraIssueRequest request, String idempotencyKey) {
        String projectKey = request.projectKey() != null ? request.projectKey() : "DOS";
        String issueType = request.issueType() != null ? request.issueType() : "Bug";
        String summary = request.summary() != null ? request.summary() : ticket.getTitle();

        log.info("Creating Jira issue for ticket [{}] in project [{}] (IdempotencyKey: {})",
                ticket.getTicketNumber(), projectKey, idempotencyKey);

        if (mockEnabled) {
            String issueKey = projectKey + "-101";
            String issueId = "10023";
            String issueUrl = baseUrl + "/browse/" + issueKey;
            log.info("Mock Jira enabled: returning simulated Jira issue [{}]", issueKey);
            return new JiraIssueResponse(issueId, issueKey, issueUrl, "SYNCHRONIZED");
        }

        try {
            Map<String, Object> fields = Map.of(
                    "project", Map.of("key", projectKey),
                    "summary", summary,
                    "description", ticket.getDescription(),
                    "issuetype", Map.of("name", issueType)
            );

            RestClient.RequestBodySpec req = restClient.post()
                    .uri("/rest/api/2/issue")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", idempotencyKey);
            applyAuth(req);

            Map<?, ?> response = req.body(Map.of("fields", fields)).retrieve().body(Map.class);

            String id = response != null && response.containsKey("id") ? String.valueOf(response.get("id")) : "10023";
            String key = response != null && response.containsKey("key") ? String.valueOf(response.get("key")) : projectKey + "-101";
            String url = baseUrl + "/browse/" + key;

            return new JiraIssueResponse(id, key, url, "SYNCHRONIZED");
        } catch (Exception ex) {
            log.error("Failed to create Jira issue for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new RuntimeException("Jira API error: " + ex.getMessage(), ex);
        }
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
        if (authToken.isBlank()) {
            return;
        }
        String lower = authToken.toLowerCase(Locale.ROOT);
        if (lower.startsWith("basic ")) {
            req.header(HttpHeaders.AUTHORIZATION, "Basic " + authToken.substring(6).trim());
        } else if (lower.startsWith("bearer ")) {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + authToken.substring(7).trim());
        } else if (!username.isBlank()) {
            String encoded = Base64.getEncoder()
                    .encodeToString((username + ":" + authToken).getBytes(StandardCharsets.UTF_8));
            req.header(HttpHeaders.AUTHORIZATION, "Basic " + encoded);
        } else {
            req.header(HttpHeaders.AUTHORIZATION, "Bearer " + authToken);
        }
    }
}
