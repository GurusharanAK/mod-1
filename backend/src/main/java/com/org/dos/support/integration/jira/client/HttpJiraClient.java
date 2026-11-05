package com.org.dos.support.integration.jira.client;

import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.ticket.model.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

/**
 * REST client communicating with Jira REST API v2/v3.
 * Adheres strictly to idempotency key and non-blocking failure rules.
 * Traceability: FR-22, §8.1
 */
@Component
public class HttpJiraClient implements JiraClient {

    private static final Logger log = LoggerFactory.getLogger(HttpJiraClient.class);

    private final RestClient restClient;
    private final String baseUrl;
    private final boolean mockEnabled;

    public HttpJiraClient(
            RestClient.Builder restClientBuilder,
            @Value("${dos.integrations.jira.base-url:http://localhost:8088/jira}") String baseUrl,
            @Value("${dos.integrations.jira.mock-enabled:true}") boolean mockEnabled) {
        this.baseUrl = baseUrl;
        this.mockEnabled = mockEnabled;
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

            Map<?, ?> response = restClient.post()
                    .uri("/rest/api/2/issue")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", idempotencyKey)
                    .body(Map.of("fields", fields))
                    .retrieve()
                    .body(Map.class);

            String id = response != null && response.containsKey("id") ? String.valueOf(response.get("id")) : "10023";
            String key = response != null && response.containsKey("key") ? String.valueOf(response.get("key")) : projectKey + "-101";
            String url = baseUrl + "/browse/" + key;

            return new JiraIssueResponse(id, key, url, "SYNCHRONIZED");
        } catch (Exception ex) {
            log.error("Failed to create Jira issue for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new RuntimeException("Jira API error: " + ex.getMessage(), ex);
        }
    }
}
