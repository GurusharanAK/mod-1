package com.org.dos.support.service.integration;

import com.org.dos.support.response.AdoWorkItemResponse;
import com.org.dos.support.request.CreateAdoWorkItemRequest;
import com.org.dos.support.entity.IntegrationLink;
import com.org.dos.support.entity.Ticket;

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
