package com.org.dos.support.dto;

/**
 * Internal decrypted Jira credentials for per-user REST execution.
 * Never serialize or log this record.
 */
public record ResolvedJiraCredentials(
        String siteUrl,
        String email,
        String apiToken,
        String accountId
) {}
