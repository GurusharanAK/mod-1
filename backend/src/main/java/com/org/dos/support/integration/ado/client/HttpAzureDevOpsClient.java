package com.org.dos.support.integration.ado.client;

import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.ado.dto.AdoWorkItemResponse;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * REST client communicating with Azure DevOps Work Item API.
 * Traceability: FR-23, §8.1, P1 §3.4
 */
@Component
public class HttpAzureDevOpsClient implements AzureDevOpsClient {

    private static final Logger log = LoggerFactory.getLogger(HttpAzureDevOpsClient.class);

    private final RestClient restClient;
    private final String baseUrl;
    private final boolean mockEnabled;
    private final String pat;

    public HttpAzureDevOpsClient(
            RestClient.Builder restClientBuilder,
            String baseUrl,
            boolean mockEnabled) {
        this(restClientBuilder, baseUrl, mockEnabled, "");
    }

    @Autowired
    public HttpAzureDevOpsClient(
            RestClient.Builder restClientBuilder,
            @Value("${dos.integrations.ado.base-url:http://localhost:8087/ado}") String baseUrl,
            @Value("${dos.integrations.ado.mock-enabled:true}") boolean mockEnabled,
            @Value("${dos.integrations.ado.pat:}") String pat) {
        this.baseUrl = baseUrl;
        this.mockEnabled = mockEnabled;
        this.pat = pat != null ? pat.trim() : "";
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

            RestClient.RequestBodySpec req = restClient.post()
                    .uri("/{project}/_apis/wit/workitems/${type}?api-version=7.0", project, workItemType)
                    .contentType(MediaType.parseMediaType("application/json-patch+json"))
                    .header("Idempotency-Key", idempotencyKey);
            applyPatAuth(req);

            Map<?, ?> response = req.body(patchDoc).retrieve().body(Map.class);

            String id = response != null && response.containsKey("id") ? String.valueOf(response.get("id")) : "50042";
            String key = "ADO-" + id;
            String url = baseUrl + "/" + project + "/_workitems/edit/" + id;

            return new AdoWorkItemResponse(id, key, url, "SYNCHRONIZED");
        } catch (Exception ex) {
            log.error("Failed to create Azure DevOps work item for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new RuntimeException("Azure DevOps API error: " + ex.getMessage(), ex);
        }
    }

    @Override
    public void syncStatus(IntegrationLink link, Ticket ticket) {
        if (mockEnabled || link == null || ticket == null) {
            log.debug("Mock/skipped outbound ADO status sync for [{}]",
                    link != null ? link.getExternalKey() : "null");
            return;
        }
        String rawId = (link.getExternalId() != null && !link.getExternalId().isBlank())
                ? link.getExternalId()
                : link.getExternalKey();
        String numericId = normalizeNumericWorkItemId(rawId);

        try {
            List<Map<String, Object>> patchDoc = List.of(
                    Map.of("op", "add", "path", "/fields/System.History",
                            "value", "DOS ticket " + ticket.getTicketNumber() + " status: " + ticket.getStatus().name())
            );
            RestClient.RequestBodySpec req = restClient.patch()
                    .uri("/_apis/wit/workitems/{id}?api-version=7.0", numericId)
                    .contentType(MediaType.parseMediaType("application/json-patch+json"));
            applyPatAuth(req);
            req.body(patchDoc).retrieve().toBodilessEntity();
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("Outbound ADO status sync failed for [{}]: {}", link.getExternalKey(), ex.getMessage());
            throw new RuntimeException("Azure DevOps sync error: " + ex.getMessage(), ex);
        }
    }

    public static String normalizeNumericWorkItemId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "Azure DevOps work item ID must be a numeric ID (e.g., 50042)");
        }
        String normalized = raw.trim();
        if (normalized.startsWith("#")) {
            normalized = normalized.substring(1).trim();
        }
        if (normalized.toUpperCase(Locale.ROOT).startsWith("ADO-")) {
            normalized = normalized.substring(4).trim();
        }
        if (!normalized.matches("^\\d+$")) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "Azure DevOps work item ID must be a numeric ID (e.g., 50042)");
        }
        return normalized;
    }

    private void applyPatAuth(RestClient.RequestBodySpec req) {
        if (!pat.isBlank()) {
            if (pat.startsWith("Bearer ") || pat.startsWith("Basic ")) {
                req.header(HttpHeaders.AUTHORIZATION, pat);
            } else {
                String encoded = Base64.getEncoder().encodeToString((":" + pat).getBytes(StandardCharsets.UTF_8));
                req.header(HttpHeaders.AUTHORIZATION, "Basic " + encoded);
            }
        }
    }
}
