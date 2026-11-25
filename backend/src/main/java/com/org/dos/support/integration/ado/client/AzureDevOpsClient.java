package com.org.dos.support.integration.ado.client;

import com.org.dos.support.integration.ado.dto.AdoWorkItemResponse;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.ticket.model.Ticket;

/**
 * Client interface for interacting with Azure DevOps REST API.
 * Traceability: FR-23, §8, P1 §3.4
 */
public interface AzureDevOpsClient {

    AdoWorkItemResponse createWorkItem(Ticket ticket, CreateAdoWorkItemRequest request, String idempotencyKey);

    default void syncStatus(IntegrationLink link, Ticket ticket) {
        // Optional status sync
    }
}
