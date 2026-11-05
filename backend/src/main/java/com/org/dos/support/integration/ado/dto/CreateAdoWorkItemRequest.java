package com.org.dos.support.integration.ado.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Request payload for linking a ticket to Azure DevOps work item.
 * Traceability: FR-23, §8
 */
public record CreateAdoWorkItemRequest(
        @NotBlank(message = "Azure DevOps project name is required")
        String project,
        String workItemType,
        String title
) {}
