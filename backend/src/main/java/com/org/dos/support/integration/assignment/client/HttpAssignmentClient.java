package com.org.dos.support.integration.assignment.client;

import com.org.dos.support.ticket.model.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

/**
 * HTTP REST implementation for dispatching tickets to the external Assignment System.
 * Adheres strictly to the Idempotency-Key header requirement.
 * Traceability: FR-11, §8.1
 */
@Component
public class HttpAssignmentClient implements AssignmentClient {

    private static final Logger log = LoggerFactory.getLogger(HttpAssignmentClient.class);

    private final RestClient restClient;
    private final boolean mockEnabled;
    private final String baseUrl;

    public HttpAssignmentClient(
            RestClient.Builder restClientBuilder,
            @Value("${dos.integrations.assignment.base-url:http://localhost:8089/assignment}") String baseUrl,
            @Value("${dos.integrations.assignment.mock-enabled:true}") boolean mockEnabled) {
        this.baseUrl = baseUrl;
        this.mockEnabled = mockEnabled;
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public AssignmentDispatchResult dispatchTicket(Ticket ticket, String idempotencyKey) {
        log.info("Dispatching ticket [{}] to Assignment System at {} (IdempotencyKey: {})",
                ticket.getTicketNumber(), baseUrl, idempotencyKey);

        if (mockEnabled) {
            log.info("Mock assignment dispatch enabled: returning simulated tracking ID for ticket [{}]", ticket.getTicketNumber());
            return new AssignmentDispatchResult(true, "ASSIGN-MOCK-" + ticket.getTicketNumber(), "Simulated dispatch success");
        }

        try {
            Map<String, Object> payload = Map.of(
                    "ticketNumber", ticket.getTicketNumber(),
                    "title", ticket.getTitle(),
                    "description", ticket.getDescription(),
                    "submissionType", ticket.getSubmissionType().name(),
                    "priority", ticket.getPriority() != null ? ticket.getPriority().name() : "P3",
                    "departmentId", ticket.getDepartmentId() != null ? ticket.getDepartmentId() : 1L
            );

            Map<?, ?> response = restClient.post()
                    .uri("/api/v1/tickets")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", idempotencyKey)
                    .body(payload)
                    .retrieve()
                    .body(Map.class);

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
