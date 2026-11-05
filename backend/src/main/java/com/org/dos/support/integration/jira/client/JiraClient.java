package com.org.dos.support.integration.jira.client;

import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.ticket.model.Ticket;

/**
 * Client interface for interacting with Jira REST API.
 * Traceability: FR-22, §8
 */
public interface JiraClient {
    JiraIssueResponse createIssue(Ticket ticket, CreateJiraIssueRequest request, String idempotencyKey);
}
