package com.org.dos.support.integration.jira.client;

import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.jira.dto.ResolvedJiraCredentials;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.ticket.model.Ticket;

import java.util.List;

/**
 * Client interface for interacting with Jira REST API.
 * Traceability: FR-22, §8, P1 §3.4
 */
public interface JiraClient {

    JiraIssueResponse createIssue(Ticket ticket, CreateJiraIssueRequest request, String idempotencyKey);

    default JiraIssueResponse createIssue(
            Ticket ticket,
            CreateJiraIssueRequest request,
            String idempotencyKey,
            ResolvedJiraCredentials userCreds,
            String assigneeAccountId) {
        return createIssue(ticket, request, idempotencyKey);
    }

    default String verifyUserCredentials(String siteUrl, String email, String apiToken) {
        return "mock-jira-acc-" + email;
    }

    default void postComment(String issueKey, String body, ResolvedJiraCredentials userCreds) {
        // Optional comment posting
    }

    default void postDeadlineNotification(String issueKey, String assigneeAccountId, String message) {
        // Optional service-account SLA notification
    }

    default void postDepartmentTicketNotification(String issueKey, List<String> resolverAccountIds, String message) {
        // Optional multi-resolver service-account department notification
    }

    default void syncStatus(IntegrationLink link, Ticket ticket) {
        // Optional status sync
    }
}
