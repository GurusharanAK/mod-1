package com.org.dos.support.integration.jira.client;

import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.ticket.model.Ticket;

/**
 * Client interface for interacting with Jira REST API.
 * Traceability: FR-22, §8, P1 §3.4
 */
public interface JiraClient {

    JiraIssueResponse createIssue(Ticket ticket, CreateJiraIssueRequest request, String idempotencyKey);

    default void syncStatus(IntegrationLink link, Ticket ticket) {
        // Optional status sync
    }
}
