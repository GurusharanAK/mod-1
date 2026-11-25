package com.org.dos.support.triage.dto;

import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.triage.model.TicketAiOverride;
import com.org.dos.support.triage.model.TicketAiTriage;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Representation of AI triage outcome and override history.
 * Traceability: FR-09, FR-10, P1 §3.2
 */
public record TriageDetailsResponse(
        Long ticketId,
        String ticketNumber,
        TicketType recommendedType,
        String recommendedCategory,
        String recommendedAffectedService,
        Long recommendedDepartmentId,
        String recommendedDepartmentName,
        TicketPriority recommendedPriority,
        BigDecimal confidenceScore,
        String rationale,
        String extractedSymptoms,
        String urgencyIndicators,
        String keywords,
        String modelVersion,
        String promptVersion,
        boolean isAutoApplied,
        List<OverrideRecordDto> overrides,
        Instant createdAt
) {
    public static TriageDetailsResponse fromEntity(TicketAiTriage triage, List<TicketAiOverride> overrides) {
        List<OverrideRecordDto> overrideDtos = overrides != null
                ? overrides.stream().map(OverrideRecordDto::fromEntity).toList()
                : List.of();

        return new TriageDetailsResponse(
                triage.getTicket().getId(),
                triage.getTicket().getTicketNumber(),
                triage.getRecommendedType(),
                triage.getRecommendedCategory(),
                triage.getRecommendedAffectedService(),
                triage.getRecommendedDepartment().getId(),
                triage.getRecommendedDepartment().getName(),
                triage.getRecommendedPriority(),
                triage.getConfidenceScore(),
                triage.getRationale(),
                triage.getExtractedSymptoms(),
                triage.getUrgencyIndicators(),
                triage.getKeywords(),
                triage.getModelVersion(),
                triage.getPromptVersion(),
                triage.isAutoApplied(),
                overrideDtos,
                triage.getCreatedAt()
        );
    }

    public record OverrideRecordDto(
            Long id,
            String overriddenByName,
            String fieldName,
            String originalValue,
            String newValue,
            String overrideReason,
            Instant createdAt
    ) {
        public static OverrideRecordDto fromEntity(TicketAiOverride o) {
            return new OverrideRecordDto(
                    o.getId(),
                    o.getOverriddenBy().getFullName(),
                    o.getFieldName(),
                    o.getOriginalValue(),
                    o.getNewValue(),
                    o.getOverrideReason(),
                    o.getCreatedAt()
            );
        }
    }
}
