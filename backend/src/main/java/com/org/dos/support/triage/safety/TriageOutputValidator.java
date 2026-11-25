package com.org.dos.support.triage.safety;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Strict JSON schema and whitelist validator for AI triage model outputs.
 * Rejects unlisted departments, invalid priorities, invalid submission types, and unconfigured categories.
 * Traceability: FR-06, FR-07, FR-08, SRS §5, P1 §3.2
 */
@Component
public class TriageOutputValidator {

    private static final Logger log = LoggerFactory.getLogger(TriageOutputValidator.class);
    private final ObjectMapper objectMapper;
    private final DynamicConfigService dynamicConfigService;

    public TriageOutputValidator(ObjectMapper objectMapper) {
        this(objectMapper, null);
    }

    @Autowired
    public TriageOutputValidator(
            ObjectMapper objectMapper,
            @Autowired(required = false) DynamicConfigService dynamicConfigService) {
        this.objectMapper = objectMapper;
        this.dynamicConfigService = dynamicConfigService;
    }

    public TriageClassificationResult validateAndParse(String rawOutput, List<Department> allowedDepartments) {
        if (rawOutput == null || rawOutput.isBlank()) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "AI triage response was empty");
        }

        String cleanedJson = extractJsonPayload(rawOutput);

        JsonNode root;
        try {
            root = objectMapper.readTree(cleanedJson);
        } catch (Exception e) {
            log.error("Failed to parse AI output as JSON: {}", e.getMessage());
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "AI triage output is not valid JSON");
        }

        // 1. Validate submission_type strictly
        TicketType submissionType = parseSubmissionType(root.path("submission_type").asText(null));

        // 2. Validate category against configured categories if present
        String category = root.path("category").asText("").trim();
        if (category.isBlank()) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "AI triage output omitted category");
        }
        validateConfiguredCategory(category);

        String affectedService = root.path("affected_service").asText("Unknown Service").trim();

        // 3. Validate recommended_department strictly against active departments (FR-07)
        String deptCandidate = root.path("recommended_department").asText("").trim();
        Department matchedDept = resolveDepartment(deptCandidate, allowedDepartments)
                .orElseThrow(() -> new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                        "AI recommended department '" + deptCandidate + "' is not in allowed departments list"));

        // 4. Validate recommended_priority strictly without coercive default (FR-08)
        String priorityCandidate = root.path("recommended_priority").asText("").trim().toUpperCase();
        TicketPriority priority;
        try {
            priority = TicketPriority.valueOf(priorityCandidate);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                    "AI recommended invalid priority '" + priorityCandidate + "'");
        }

        // 5. Validate confidence_score
        if (!root.has("confidence_score") || !root.path("confidence_score").isNumber()) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "AI triage output missing numeric confidence_score");
        }
        double rawConf = root.path("confidence_score").asDouble();
        if (rawConf < 0.0 || rawConf > 1.0) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                    "AI confidence_score out of [0,1] bounds: " + rawConf);
        }
        BigDecimal confidence = BigDecimal.valueOf(rawConf).setScale(4, RoundingMode.HALF_UP);

        // 6. Rationale & symptoms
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
        if (candidate == null || candidate.isBlank() || allowedDepartments == null) {
            return Optional.empty();
        }
        String normalized = candidate.trim();
        return allowedDepartments.stream()
                .filter(Department::isActive)
                .filter(d -> d.getCode().equalsIgnoreCase(normalized) || d.getName().equalsIgnoreCase(normalized))
                .findFirst();
    }

    private void validateConfiguredCategory(String category) {
        if (dynamicConfigService == null) {
            return;
        }
        String allowedCsv = dynamicConfigService.getString("ai.triage.allowed-categories", "");
        if (allowedCsv.isBlank()) {
            return;
        }
        Set<String> allowed = Arrays.stream(allowedCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(String::toLowerCase)
                .collect(Collectors.toSet());
        if (!allowed.isEmpty() && !allowed.contains(category.toLowerCase())) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                    "AI recommended unconfigured category '" + category + "'");
        }
    }

    private TicketType parseSubmissionType(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "AI triage output missing submission_type");
        }
        String normalized = candidate.trim().toUpperCase();
        if ("SERVICE_REQUEST".equals(normalized)) {
            return TicketType.REQUEST;
        }
        try {
            return TicketType.valueOf(normalized);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                    "AI recommended invalid submission_type '" + candidate + "'");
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
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline != -1) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }
}
