package com.org.dos.support.ticket.dto;

import com.org.dos.support.integration.model.IntegrationLink;

import java.time.Instant;

/**
 * Embedded summary of external Jira / Azure DevOps links on a ticket response.
 * Traceability: FR-22, FR-23, §3.1
 */
public record IntegrationLinkSummaryResponse(
        Long id,
        String systemType,
        String externalId,
        String externalKey,
        String externalUrl,
        String syncStatus,
        Instant lastSyncAt
) {
    public static IntegrationLinkSummaryResponse fromEntity(IntegrationLink link) {
        return new IntegrationLinkSummaryResponse(
                link.getId(),
                link.getSystemType(),
                link.getExternalId(),
                link.getExternalKey(),
                link.getExternalUrl(),
                link.getSyncStatus(),
                link.getLastSyncAt()
        );
    }
}
