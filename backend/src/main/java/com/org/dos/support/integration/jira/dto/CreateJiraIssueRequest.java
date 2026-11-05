package com.org.dos.support.integration.jira.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Request payload for linking a ticket to Jira.
 * Traceability: FR-22, §8
 */
public record CreateJiraIssueRequest(
        @NotBlank(message = "Jira project key is required")
        String projectKey,
        String issueType,
        String summary
) {}
