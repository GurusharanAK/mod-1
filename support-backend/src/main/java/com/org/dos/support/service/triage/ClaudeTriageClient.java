package com.org.dos.support.service.triage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.exception.BusinessException;
import com.org.dos.support.exception.TransientTriageException;
import com.org.dos.support.enums.ErrorCode;
import com.org.dos.support.entity.Ticket;
import com.org.dos.support.dto.TriageClassificationResult;
import com.org.dos.support.entity.Department;
import com.org.dos.support.util.PromptSanitizer;
import com.org.dos.support.util.TriageOutputValidator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Anthropic Claude API triage client.
 * When an API key is configured (or in prod profile), failures throw {@link BusinessException}
 * with {@link ErrorCode#AI_TRIAGE_FAILED} instead of silently masquerading behind heuristic fallback.
 * Traceability: FR-05, FR-06, OQ-10, OQ-11, P1 §3.2
 */
@Component
public class ClaudeTriageClient implements TriageClient {

    private static final Logger log = LoggerFactory.getLogger(ClaudeTriageClient.class);
    private static final String ANTHROPIC_API_URL = "https://api.anthropic.com/v1/messages";

    private final PromptSanitizer promptSanitizer;
    private final TriageOutputValidator outputValidator;
    private final LocalFallbackTriageClient fallbackClient;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Environment environment;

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
        this(promptSanitizer, outputValidator, fallbackClient, objectMapper, null);
    }

    @Autowired
    public ClaudeTriageClient(
            PromptSanitizer promptSanitizer,
            TriageOutputValidator outputValidator,
            LocalFallbackTriageClient fallbackClient,
            ObjectMapper objectMapper,
            @Autowired(required = false) Environment environment) {
        this.promptSanitizer = promptSanitizer;
        this.outputValidator = outputValidator;
        this.fallbackClient = fallbackClient;
        this.objectMapper = objectMapper;
        this.environment = environment;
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
        return classify(ticket, allowedDepartments, promptSanitizer.buildSystemPrompt(allowedDepartments));
    }

    @Override
    public TriageClassificationResult classify(Ticket ticket, List<Department> allowedDepartments, String systemPrompt) {
        boolean isProd = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod");

        if (apiKey == null || apiKey.isBlank()) {
            if (isProd) {
                throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                        "Claude API key is required in production profile for AI triage");
            }
            log.debug("No Claude API key configured (non-prod); delegating triage to local rule-based fallback");
            return fallbackClient.classify(ticket, allowedDepartments);
        }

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
                JsonNode contentNode = responseNode.path("content");
                if (!contentNode.isArray() || contentNode.isEmpty()) {
                    throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "Empty content array in Claude response");
                }
                String assistantContent = contentNode.get(0).path("text").asText("");
                return outputValidator.validateAndParse(assistantContent, allowedDepartments);
            }

            log.warn("Claude API call failed with status {} for ticket [{}]",
                    response.statusCode(), ticket.getTicketNumber());
            int status = response.statusCode();
            if (status == 429 || status >= 500) {
                throw new TransientTriageException("Claude API transient HTTP " + status);
            }
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                    "Claude API returned HTTP " + status);
        } catch (BusinessException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            log.warn("Claude API timeout for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new TransientTriageException("Claude API request timed out", ex);
        } catch (IOException ex) {
            log.warn("Claude API network/IO failure for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new TransientTriageException("Claude API I/O failure: " + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TransientTriageException("Claude API call interrupted", ex);
        } catch (Exception e) {
            log.error("Failed to invoke Claude API for ticket [{}]: {}",
                    ticket.getTicketNumber(), e.getMessage());
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                    "Claude API invocation failed: " + e.getMessage());
        }
    }
}
