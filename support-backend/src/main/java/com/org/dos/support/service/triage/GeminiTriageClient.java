package com.org.dos.support.service.triage;

import com.org.dos.support.exception.TransientTriageException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.exception.BusinessException;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Google Gemini API triage client supporting Gemini 3.5/3.8 Flash and Gemini 4 models.
 * Sends API keys strictly via {@code x-goog-api-key} header and enforces strict failure semantics
 * ({@link ErrorCode#AI_TRIAGE_FAILED}) whenever configured or running in prod profile.
 */
@Component
public class GeminiTriageClient implements TriageClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiTriageClient.class);

    private final PromptSanitizer promptSanitizer;
    private final TriageOutputValidator outputValidator;
    private final LocalFallbackTriageClient fallbackClient;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Environment environment;

    private String apiKey;
    private String modelName;
    private String baseUrl;
    private int timeoutSeconds;

    @Autowired
    public GeminiTriageClient(
            PromptSanitizer promptSanitizer,
            TriageOutputValidator outputValidator,
            LocalFallbackTriageClient fallbackClient,
            ObjectMapper objectMapper,
            @Autowired(required = false) Environment environment,
            @Value("${dos.ai.gemini.api-key:}") String apiKey,
            @Value("${dos.ai.gemini.model:gemini-3.5-flash-lite}") String modelName,
            @Value("${dos.ai.gemini.base-url:https://generativelanguage.googleapis.com}") String baseUrl,
            @Value("${dos.ai.gemini.timeout-seconds:30}") int timeoutSeconds) {
        this(
                promptSanitizer,
                outputValidator,
                fallbackClient,
                objectMapper,
                environment,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
                apiKey,
                modelName,
                baseUrl,
                timeoutSeconds
        );
    }

    public GeminiTriageClient(
            PromptSanitizer promptSanitizer,
            TriageOutputValidator outputValidator,
            LocalFallbackTriageClient fallbackClient,
            ObjectMapper objectMapper,
            Environment environment,
            HttpClient httpClient,
            String apiKey,
            String modelName,
            String baseUrl,
            int timeoutSeconds) {
        this.promptSanitizer = promptSanitizer;
        this.outputValidator = outputValidator;
        this.fallbackClient = fallbackClient;
        this.objectMapper = objectMapper;
        this.environment = environment;
        this.httpClient = httpClient;
        this.apiKey = apiKey != null ? apiKey : "";
        this.modelName = (modelName != null && !modelName.isBlank()) ? modelName : "gemini-3.5-flash-lite";
        this.baseUrl = (baseUrl != null && !baseUrl.isBlank()) ? baseUrl : "https://generativelanguage.googleapis.com";
        this.timeoutSeconds = timeoutSeconds > 0 ? timeoutSeconds : 30;
    }

    @Override
    public String getModelVersion() {
        return (apiKey != null && !apiKey.isBlank()) ? "gemini:" + modelName : fallbackClient.getModelVersion();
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
                        "Gemini API key is required in production profile when GEMINI provider is selected");
            }
            log.warn("No Gemini API key configured (non-prod); delegating triage to local rule-based fallback");
            return fallbackClient.classify(ticket, allowedDepartments);
        }

        String userPrompt = promptSanitizer.buildUserPrompt(ticket);
        String effectiveSystemPrompt = (systemPrompt != null && !systemPrompt.isBlank())
                ? systemPrompt
                : promptSanitizer.buildSystemPrompt(allowedDepartments);

        String endpoint = normalizeBaseUrl(baseUrl) + "/v1beta/models/" + modelName + ":generateContent";

        try {
            Map<String, Object> generationConfig = new LinkedHashMap<>();
            generationConfig.put("temperature", 0.1);
            generationConfig.put("maxOutputTokens", 1024);
            generationConfig.put("responseMimeType", "application/json");
            generationConfig.put("responseJsonSchema", buildResponseJsonSchema(allowedDepartments));

            Map<String, Object> requestBody = new LinkedHashMap<>();
            requestBody.put("systemInstruction", Map.of("parts", List.of(Map.of("text", effectiveSystemPrompt))));
            requestBody.put("contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", userPrompt)))));
            requestBody.put("generationConfig", generationConfig);

            String requestJson = objectMapper.writeValueAsString(requestBody);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", apiKey)
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .POST(HttpRequest.BodyPublishers.ofString(requestJson))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                JsonNode root = objectMapper.readTree(response.body());
                JsonNode candidates = root.path("candidates");
                if (!candidates.isArray() || candidates.isEmpty()) {
                    throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                            "Empty or blocked candidates in Gemini API response");
                }

                JsonNode parts = candidates.get(0).path("content").path("parts");
                if (!parts.isArray() || parts.isEmpty()) {
                    throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                            "Empty content parts in Gemini API response");
                }

                String extractedText = null;
                for (JsonNode part : parts) {
                    if (part.path("thought").asBoolean(false)) {
                        continue;
                    }
                    String candidateText = part.path("text").asText("");
                    if (!candidateText.isBlank()) {
                        extractedText = candidateText;
                        break;
                    }
                }

                if (extractedText == null || extractedText.isBlank()) {
                    throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                            "Gemini API response contained no non-thought JSON text part");
                }

                return outputValidator.validateAndParse(extractedText, allowedDepartments);
            }

            int status = response.statusCode();
            String errorDetail = extractErrorDetail(response.body());
            if (errorDetail != null) {
                log.warn("Gemini API call failed with status {} for ticket [{}]: {}",
                        status, ticket.getTicketNumber(), errorDetail);
            } else {
                log.warn("Gemini API call failed with status {} for ticket [{}]",
                        status, ticket.getTicketNumber());
            }
            String message = "Gemini API returned HTTP " + status + (errorDetail != null ? ": " + errorDetail : "");
            if (status == 429 || status >= 500) {
                throw new TransientTriageException("Gemini API transient HTTP " + status
                        + (errorDetail != null ? ": " + errorDetail : ""));
            }
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, message);
        } catch (BusinessException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            log.warn("Gemini API timeout for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new TransientTriageException("Gemini API request timed out", ex);
        } catch (IOException ex) {
            log.warn("Gemini API network/IO failure for ticket [{}]: {}", ticket.getTicketNumber(), ex.getMessage());
            throw new TransientTriageException("Gemini API I/O failure: " + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TransientTriageException("Gemini API call interrupted", ex);
        } catch (Exception ex) {
            log.error("Failed to invoke Gemini API for ticket [{}]: {}",
                    ticket.getTicketNumber(), ex.getMessage());
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                    "Gemini API invocation failed: " + ex.getMessage());
        }
    }

    private String normalizeBaseUrl(String rawUrl) {
        String trimmed = rawUrl.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private String extractErrorDetail(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        String rawDetail = null;
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode errorNode = root.path("error");
            if (errorNode.isObject()) {
                rawDetail = errorNode.path("message").asText("").trim();
            } else if (errorNode.isTextual()) {
                rawDetail = errorNode.asText("").trim();
            }
        } catch (Exception ignored) {
            rawDetail = responseBody.trim();
        }
        if (rawDetail == null || rawDetail.isBlank()) {
            return null;
        }
        String collapsed = rawDetail.replaceAll("\\s+", " ").trim();
        return collapsed.length() > 240 ? collapsed.substring(0, 240) + "..." : collapsed;
    }

    private Map<String, Object> buildResponseJsonSchema(List<Department> allowedDepartments) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("submission_type", Map.of("type", "string", "enum", List.of("REQUEST", "BUG", "INCIDENT", "OTHER")));
        props.put("category", Map.of("type", "string"));
        props.put("affected_service", Map.of("type", "string"));

        List<String> activeDeptCodes = allowedDepartments == null ? List.of() : allowedDepartments.stream()
                .filter(d -> d != null && d.isActive() && d.getCode() != null && !d.getCode().isBlank())
                .map(Department::getCode)
                .distinct()
                .toList();
        if (!activeDeptCodes.isEmpty()) {
            props.put("recommended_department", Map.of("type", "string", "enum", activeDeptCodes));
        } else {
            props.put("recommended_department", Map.of("type", "string"));
        }

        props.put("recommended_priority", Map.of("type", "string", "enum", List.of("P1", "P2", "P3", "P4")));
        props.put("confidence_score", Map.of("type", "number"));
        props.put("rationale", Map.of("type", "string"));
        props.put("extracted_symptoms", Map.of("type", "array", "items", Map.of("type", "string")));
        props.put("urgency_indicators", Map.of("type", "array", "items", Map.of("type", "string")));
        props.put("keywords", Map.of("type", "array", "items", Map.of("type", "string")));

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of(
                "submission_type",
                "category",
                "affected_service",
                "recommended_department",
                "recommended_priority",
                "confidence_score",
                "rationale"
        ));
        return schema;
    }
}
