package com.org.dos.support.dto;

import com.org.dos.support.enums.TicketPriority;
import com.org.dos.support.enums.TicketType;

import java.math.BigDecimal;
import java.util.List;

/**
 * Validated structured classification output from AI triage.
 * Traceability: FR-06, FR-07, FR-08
 */
public record TriageClassificationResult(
        TicketType submissionType,
        String category,
        String affectedService,
        String recommendedDepartmentCode,
        TicketPriority recommendedPriority,
        BigDecimal confidenceScore,
        String rationale,
        List<String> extractedSymptoms,
        List<String> urgencyIndicators,
        List<String> keywords,
        String rawJson
) {}
