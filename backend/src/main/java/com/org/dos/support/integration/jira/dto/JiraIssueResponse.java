package com.org.dos.support.integration.jira.dto;

public record JiraIssueResponse(
        String externalId,
        String externalKey,
        String externalUrl,
        String syncStatus
) {}
