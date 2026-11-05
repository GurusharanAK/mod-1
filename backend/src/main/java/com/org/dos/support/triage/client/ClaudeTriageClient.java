package com.org.dos.support.triage.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.safety.PromptSanitizer;
import com.org.dos.support.triage.safety.TriageOutputValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Anthropic Claude API triage client.
 * Calls Claude with defense-in-depth prompt boundaries, and falls back to LocalFallbackTriageClient
 * when API key is unconfigured or during external connectivity failures.
 * Traceability: FR-05, FR-06, OQ-10, OQ-11
 */
@Component
@Primary
public class ClaudeTriageClient implements TriageClient {

    private static final Logger log = LoggerFactory.getLogger(ClaudeTriageClient.class);
    private static final String ANTHROPIC_API_URL = "https://api.anthropic.com/v1/messages";

    private final PromptSanitizer promptSanitizer;
    private final TriageOutputValidator outputValidator;
    private final LocalFallbackTriageClient fallbackClient;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Value("${dos.ai.api-key:}")
    private String apiKey;

    @Value("${dos.triage.ai.model-name:claude-3-5-sonnet-20241022}")
    private String modelName;

    @Value("${dos.triage.ai.timeout-seconds:30}")
    private int timeoutSeconds;

    public ClaudeTriageClient(
            PromptSanitizer promptSanitizer,
            TriageOutputValidator outputValidator,
            LocalFallbackTriageClient fallbackClient,
            ObjectMapper objectMapper) {
        this.promptSanitizer = promptSanitizer;
        this.outputValidator = outputValidator;
        this.fallbackClient = fallbackClient;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public String getModelVersion() {
        return (apiKey != null && !apiKey.isBlank()) ? modelName : fallbackClient.getModelVersion();
    }

    @Override
    public TriageClassificationResult classify(Ticket ticket, List<Department> allowedDepartments) {
        if (apiKey == null || apiKey.isBlank()) {
            log.debug("No Claude API key configured; delegating triage to local rule-based fallback");
            return fallbackClient.classify(ticket, allowedDepartments);
        }

        String systemPrompt = promptSanitizer.buildSystemPrompt(allowedDepartments);
        String userPrompt = promptSanitizer.buildUserPrompt(ticket);

        try {
            Map<String, Object> requestBody = Map.of(
                    "model", modelName,
                    "max_tokens", 1024,
                    "temperature", 0.1,
                    "system", systemPrompt,
                    "messages", List.of(Map.of("role", "user", "content", userPrompt))
            );

            String requestJson = objectMapper.writeValueAsString(requestBody);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(ANTHROPIC_API_URL))
                    .header("Content-Type", "application/json")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                JsonNode responseNode = objectMapper.readTree(response.body());
                String assistantContent = responseNode.path("content").get(0).path("text").asText("");
                return outputValidator.validateAndParse(assistantContent, allowedDepartments);
            } else {
                log.warn("Claude API call returned non-200 status code: {}. Body: {}. Falling back to rule engine.",
                        response.statusCode(), response.body());
                return fallbackClient.classify(ticket, allowedDepartments);
            }
        } catch (Exception e) {
            log.error("Failed to invoke Claude API for ticket [{}]: {}. Falling back to rule engine.",
                    ticket.getTicketNumber(), e.getMessage());
            return fallbackClient.classify(ticket, allowedDepartments);
        }
    }
}
