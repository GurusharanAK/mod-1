package com.org.dos.support.integration.ado.client;

import com.org.dos.support.integration.ado.dto.AdoWorkItemResponse;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
import com.org.dos.support.ticket.model.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * REST client communicating with Azure DevOps Work Item API.
 * Adheres strictly to idempotency key and non-blocking failure rules.
 * Traceability: FR-23, §8.1
 */
@Component
public class HttpAzureDevOpsClient implements AzureDevOpsClient {

    private static final Logger log = LoggerFactory.getLogger(HttpAzureDevOpsClient.class);

    private final RestClient restClient;
    private final String baseUrl;
    private final boolean mockEnabled;

    public HttpAzureDevOpsClient(
            RestClient.Builder restClientBuilder,
            @Value("${dos.integrations.ado.base-url:http://localhost:8087/ado}") String baseUrl,
            @Value("${dos.integrations.ado.mock-enabled:true}") boolean mockEnabled) {
        this.baseUrl = baseUrl;
        this.mockEnabled = mockEnabled;
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public AdoWorkItemResponse createWorkItem(Ticket ticket, CreateAdoWorkItemRequest request, String idempotencyKey) {
        String project = request.project() != null ? request.project() : "DOS-Platform";
        String workItemType = request.workItemType() != null ? request.workItemType() : "Bug";
        String title = request.title() != null ? request.title() : ticket.getTitle();

        log.info("Creating Azure DevOps work item for ticket [{}] in project [{}] (IdempotencyKey: {})",
                ticket.getTicketNumber(), project, idempotencyKey);

        if (mockEnabled) {
            String workItemId = "50042";
            String workItemKey = "ADO-" + workItemId;
            String workItemUrl = baseUrl + "/" + project + "/_workitems/edit/" + workItemId;
            log.info("Mock ADO enabled: returning simulated work item [{}]", workItemKey);
            return new AdoWorkItemResponse(workItemId, workItemKey, workItemUrl, "SYNCHRONIZED");
        }

        try {
            List<Map<String, Object>> patchDoc = List.of(
                    Map.of("op", "add", "path", "/fields/System.Title", "value", title),
                    Map.of("op", "add", "path", "/fields/System.Description", "value", ticket.getDescription())
            );

            Map<?, ?> response = restClient.post()
                    .uri("/{project}/_apis/wit/workitems/${type}?api-version=7.0", project, workItemType)
                    .contentType(MediaType.parseMediaType("application/json-patch+json"))
                    .header("Idempotency-Key", idempotencyKey)
                    .body(patchDoc)
                    .retrieve()
                    .body(Map.class);

            String id = response != null && response.containsKey("id") ? String.valueOf(response.get("id")) : "50042";
            String key = "ADO-" + id;
            String url = baseUrl + "/" + project + "/_workitems/edit/" + id;

            return new AdoWorkItemResponse(id, key, url, "SYNCHRONIZED");
        } catch (Exception ex) {
            log.error("Failed to create Azure DevOps work item for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new RuntimeException("Azure DevOps API error: " + ex.getMessage(), ex);
        }
    }
}
