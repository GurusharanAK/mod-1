package com.org.dos.support.triage.safety;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Strict JSON schema and whitelist validator for AI triage model outputs.
 * Enforces that recommended departments match active database entries and priority matches the P1-P4 scale.
 * Traceability: FR-06, FR-07, FR-08, SRS §5
 */
@Component
public class TriageOutputValidator {

    private static final Logger log = LoggerFactory.getLogger(TriageOutputValidator.class);
    private final ObjectMapper objectMapper;

    public TriageOutputValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Validates and parses raw AI output into a structured, validated TriageClassificationResult.
     */
    public TriageClassificationResult validateAndParse(String rawOutput, List<Department> allowedDepartments) {
        if (rawOutput == null || rawOutput.isBlank()) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "AI triage response was empty");
        }

        String cleanedJson = extractJsonPayload(rawOutput);

        JsonNode root;
        try {
            root = objectMapper.readTree(cleanedJson);
        } catch (Exception e) {
            log.error("Failed to parse AI output as JSON: {}", cleanedJson, e);
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "AI triage output is not valid JSON");
        }

        // 1. Validate submission_type
        TicketType submissionType = parseSubmissionType(root.path("submission_type").asText(null));

        // 2. Validate category & affected_service
        String category = root.path("category").asText("General Support").trim();
        String affectedService = root.path("affected_service").asText("Unknown Service").trim();

        // 3. Validate recommended_department (FR-07)
        String deptCandidate = root.path("recommended_department").asText("").trim();
        Department matchedDept = resolveDepartment(deptCandidate, allowedDepartments)
                .orElseThrow(() -> new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                        "AI recommended department '" + deptCandidate + "' is not in allowed departments list"));

        // 4. Validate recommended_priority (FR-08)
        String priorityCandidate = root.path("recommended_priority").asText("").trim().toUpperCase();
        TicketPriority priority;
        try {
            priority = TicketPriority.valueOf(priorityCandidate);
        } catch (Exception e) {
            log.warn("Invalid priority from AI: '{}'. Defaulting to P3", priorityCandidate);
            priority = TicketPriority.P3;
        }

        // 5. Validate confidence_score
        BigDecimal confidence;
        try {
            double rawConf = root.path("confidence_score").asDouble(0.5);
            if (rawConf < 0.0 || rawConf > 1.0) {
                log.warn("Confidence score out of range: {}. Clamping.", rawConf);
                rawConf = Math.max(0.0, Math.min(1.0, rawConf));
            }
            confidence = BigDecimal.valueOf(rawConf).setScale(4, RoundingMode.HALF_UP);
        } catch (Exception e) {
            confidence = BigDecimal.valueOf(0.5000);
        }

        // 6. Validate rationale & symptoms
        String rationale = root.path("rationale").asText("Automated triage classification.").trim();
        List<String> extractedSymptoms = extractStringList(root.path("extracted_symptoms"));
        List<String> urgencyIndicators = extractStringList(root.path("urgency_indicators"));
        List<String> keywords = extractStringList(root.path("keywords"));

        return new TriageClassificationResult(
                submissionType,
                category,
                affectedService,
                matchedDept.getCode(),
                priority,
                confidence,
                rationale,
                extractedSymptoms,
                urgencyIndicators,
                keywords,
                cleanedJson
        );
    }

    private Optional<Department> resolveDepartment(String candidate, List<Department> allowedDepartments) {
        if (candidate == null || candidate.isBlank()) {
            return Optional.empty();
        }
        String normalized = candidate.trim().toLowerCase();
        return allowedDepartments.stream()
                .filter(d -> d.getCode().equalsIgnoreCase(normalized)
                        || d.getName().equalsIgnoreCase(normalized)
                        || normalized.contains(d.getCode().toLowerCase())
                        || normalized.contains(d.getName().toLowerCase()))
                .findFirst();
    }

    private TicketType parseSubmissionType(String candidate) {
        if (candidate == null) {
            return TicketType.BUG;
        }
        try {
            return TicketType.valueOf(candidate.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            if (candidate.toUpperCase().contains("REQ")) {
                return TicketType.SERVICE_REQUEST;
            }
            if (candidate.toUpperCase().contains("INC")) {
                return TicketType.INCIDENT;
            }
            return TicketType.BUG;
        }
    }

    private List<String> extractStringList(JsonNode node) {
        List<String> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                if (!item.asText().isBlank()) {
                    list.add(item.asText().trim());
                }
            }
        }
        return list;
    }

    private String extractJsonPayload(String raw) {
        String trimmed = raw.trim();
        // Remove markdown formatting like ```json ... ```
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastBackticks = trimmed.lastIndexOf("```");
            if (firstNewline != -1 && lastBackticks > firstNewline) {
                trimmed = trimmed.substring(firstNewline + 1, lastBackticks).trim();
            }
        }
        // Extract content between first { and last }
        int firstBrace = trimmed.indexOf('{');
        int lastBrace = trimmed.lastIndexOf('}');
        if (firstBrace != -1 && lastBrace > firstBrace) {
            return trimmed.substring(firstBrace, lastBrace + 1);
        }
        return trimmed;
    }
}
