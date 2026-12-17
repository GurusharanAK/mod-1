package com.org.dos.support.service.integration;

import com.org.dos.support.dto.AssignmentDispatchResult;
import com.org.dos.support.entity.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP REST implementation for dispatching tickets to the external Assignment System.
 * Enriches payload with classification, SLA deadlines, public ticket URL, and optional Bearer token.
 * Traceability: FR-11, §8.1, P1 §3.4
 */
@Component
public class HttpAssignmentClient implements AssignmentClient {

    private static final Logger log = LoggerFactory.getLogger(HttpAssignmentClient.class);

    private final RestClient restClient;
    private final boolean mockEnabled;
    private final String baseUrl;
    private final String apiToken;
    private final String publicBaseUrl;

    public HttpAssignmentClient(
            RestClient.Builder restClientBuilder,
            String baseUrl,
            boolean mockEnabled) {
        this(restClientBuilder, baseUrl, mockEnabled, "", "http://localhost");
    }

    @Autowired
    public HttpAssignmentClient(
            RestClient.Builder restClientBuilder,
            @Value("${dos.integrations.assignment.base-url:http://localhost:8089/assignment}") String baseUrl,
            @Value("${dos.integrations.assignment.mock-enabled:true}") boolean mockEnabled,
            @Value("${dos.integrations.assignment.api-token:}") String apiToken,
            @Value("${dos.app.public-base-url:http://localhost}") String publicBaseUrl) {
        this.baseUrl = baseUrl;
        this.mockEnabled = mockEnabled;
        this.apiToken = apiToken != null ? apiToken.trim() : "";
        this.publicBaseUrl = publicBaseUrl != null ? publicBaseUrl.replaceAll("/+$", "") : "http://localhost";
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public AssignmentDispatchResult dispatchTicket(Ticket ticket, String idempotencyKey) {
        log.info("Dispatching ticket [{}] to Assignment System at {} (IdempotencyKey: {})",
                ticket.getTicketNumber(), baseUrl, idempotencyKey);

        if (mockEnabled) {
            log.info("Mock assignment dispatch enabled: returning simulated tracking ID for ticket [{}]",
                    ticket.getTicketNumber());
            return new AssignmentDispatchResult(true, "ASSIGN-MOCK-" + ticket.getTicketNumber(),
                    "Simulated dispatch success");
        }

        try {
            Map<String, Object> classification = new LinkedHashMap<>();
            classification.put("submissionType", ticket.getSubmissionType().name());
            classification.put("category", ticket.getCategory() != null ? ticket.getCategory() : "");
            classification.put("affectedService", ticket.getAffectedService() != null ? ticket.getAffectedService() : "");

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ticketId", ticket.getId());
            payload.put("ticketNumber", ticket.getTicketNumber());
            payload.put("title", ticket.getTitle());
            payload.put("description", ticket.getDescription());
            payload.put("submissionType", ticket.getSubmissionType().name());
            payload.put("classification", classification);
            payload.put("priority", ticket.getPriority() != null ? ticket.getPriority().name() : "P3");
            payload.put("departmentId", ticket.getDepartmentId() != null ? ticket.getDepartmentId() : 1L);
            payload.put("responseDeadline", ticket.getResponseDeadline() != null ? ticket.getResponseDeadline().toString() : null);
            payload.put("resolutionDeadline", ticket.getResolutionDeadline() != null ? ticket.getResolutionDeadline().toString() : null);
            payload.put("ticketUrl", publicBaseUrl + "/tickets/" + ticket.getId());

            RestClient.RequestBodySpec req = restClient.post()
                    .uri("/api/v1/tickets")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", idempotencyKey);

            if (!apiToken.isBlank()) {
                String authVal = apiToken.startsWith("Bearer ") ? apiToken : "Bearer " + apiToken;
                req.header(HttpHeaders.AUTHORIZATION, authVal);
            }

            Map<?, ?> response = req.body(payload).retrieve().body(Map.class);

            String trackingId = response != null && response.containsKey("trackingId")
                    ? String.valueOf(response.get("trackingId"))
                    : "ASSIGN-" + ticket.getTicketNumber();

            return new AssignmentDispatchResult(true, trackingId, "Dispatched successfully");
        } catch (Exception ex) {
            log.error("Failed to dispatch ticket [{}] to Assignment System: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new RuntimeException("Assignment System error: " + ex.getMessage(), ex);
        }
    }
}
