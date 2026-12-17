package com.org.dos.support.integration.jira.dto;

import java.time.Instant;

public record JiraConnectionStatusResponse(
        boolean connected,
        String jiraSiteUrl,
        String jiraEmail,
        String jiraAccountId,
        Instant connectedAt
) {
    public static JiraConnectionStatusResponse disconnected() {
        return new JiraConnectionStatusResponse(false, null, null, null, null);
    }
}
