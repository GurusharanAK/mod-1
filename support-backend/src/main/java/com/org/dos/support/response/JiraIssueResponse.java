package com.org.dos.support.response;

public record JiraIssueResponse(
        String externalId,
        String externalKey,
        String externalUrl,
        String syncStatus
) {}
