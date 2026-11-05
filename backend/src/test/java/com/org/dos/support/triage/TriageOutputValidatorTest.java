package com.org.dos.support.triage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.safety.TriageOutputValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for JSON schema and whitelist validation of AI triage output.
 * Traceability: FR-06, FR-07, FR-08, SRS §5
 */
class TriageOutputValidatorTest {

    private TriageOutputValidator validator;
    private List<Department> allowedDepartments;

    @BeforeEach
    void setUp() {
        validator = new TriageOutputValidator(new ObjectMapper());
        allowedDepartments = List.of(
                new Department("IT_SUPPORT", "IT Support", "Hardware & desktop"),
                new Department("INFOSEC", "Information Security", "Security & VPN"),
                new Department("DEVOPS_INFRA", "DevOps & Cloud Infrastructure", "Cloud & servers")
        );
    }

    @Test
    @DisplayName("FR-06/FR-07/FR-08: Successfully parses valid JSON adhering to schema and department whitelist")
    void shouldParseValidJsonSuccessfully() {
        String validJson = """
                {
                  "submission_type": "BUG",
                  "category": "Network & Security",
                  "affected_service": "GlobalProtect VPN",
                  "recommended_department": "INFOSEC",
                  "recommended_priority": "P2",
                  "confidence_score": 0.88,
                  "rationale": "VPN certificate error blocks remote worker connectivity.",
                  "extracted_symptoms": ["TLS alert received", "Handshake timeout"],
                  "urgency_indicators": ["Remote worker blocked"],
                  "keywords": ["vpn", "tls", "handshake"]
                }
                """;

        TriageClassificationResult result = validator.validateAndParse(validJson, allowedDepartments);

        assertNotNull(result);
        assertEquals(TicketType.BUG, result.submissionType());
        assertEquals("Network & Security", result.category());
        assertEquals("INFOSEC", result.recommendedDepartmentCode());
        assertEquals(TicketPriority.P2, result.recommendedPriority());
        assertEquals(new BigDecimal("0.8800"), result.confidenceScore());
        assertEquals(2, result.extractedSymptoms().size());
        assertEquals(3, result.keywords().size());
    }

    @Test
    @DisplayName("FR-06: Automatically strips markdown code block fences before parsing")
    void shouldStripMarkdownFences() {
        String markdownJson = """
                ```json
                {
                  "submission_type": "SERVICE_REQUEST",
                  "category": "Hardware",
                  "affected_service": "Laptop Monitor",
                  "recommended_department": "IT_SUPPORT",
                  "recommended_priority": "P3",
                  "confidence_score": 0.90,
                  "rationale": "Monitor replacement request.",
                  "extracted_symptoms": [],
                  "urgency_indicators": [],
                  "keywords": ["monitor"]
                }
                ```
                """;

        TriageClassificationResult result = validator.validateAndParse(markdownJson, allowedDepartments);
        assertNotNull(result);
        assertEquals("IT_SUPPORT", result.recommendedDepartmentCode());
        assertEquals(TicketPriority.P3, result.recommendedPriority());
    }

    @Test
    @DisplayName("FR-07: Rejects AI response recommending department not in allowed whitelist")
    void shouldRejectUnlistedDepartment() {
        String invalidDeptJson = """
                {
                  "submission_type": "BUG",
                  "category": "Finance",
                  "affected_service": "Tax Calculator",
                  "recommended_department": "UNAUTHORIZED_DEPARTMENT_XYZ",
                  "recommended_priority": "P3",
                  "confidence_score": 0.80,
                  "rationale": "Finance tool defect."
                }
                """;

        BusinessException ex = assertThrows(BusinessException.class, () ->
                validator.validateAndParse(invalidDeptJson, allowedDepartments));

        assertEquals(ErrorCode.AI_TRIAGE_FAILED, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("not in allowed departments list"));
    }

    @Test
    @DisplayName("FR-06: Rejects malformed JSON with AI_TRIAGE_FAILED")
    void shouldRejectMalformedJson() {
        String malformed = "{ this is not json }";

        BusinessException ex = assertThrows(BusinessException.class, () ->
                validator.validateAndParse(malformed, allowedDepartments));

        assertEquals(ErrorCode.AI_TRIAGE_FAILED, ex.getErrorCode());
    }
}
