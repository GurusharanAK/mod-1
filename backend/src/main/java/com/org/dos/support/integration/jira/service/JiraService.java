package com.org.dos.support.integration.jira.service;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.jira.client.JiraClient;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Service coordinating Jira issue creation and synchronization.
 * Follows the critical rule: integration failure does NOT fail or block ticket workflow (§8, FR-22).
 */
@Service
public class JiraService {

    private static final Logger log = LoggerFactory.getLogger(JiraService.class);

    private final TicketRepository ticketRepository;
    private final IntegrationLinkRepository linkRepository;
    private final JiraClient jiraClient;
    private final IntegrationRetryService retryService;

    public JiraService(
            TicketRepository ticketRepository,
            IntegrationLinkRepository linkRepository,
            JiraClient jiraClient,
            IntegrationRetryService retryService) {
        this.ticketRepository = ticketRepository;
        this.linkRepository = linkRepository;
        this.jiraClient = jiraClient;
        this.retryService = retryService;
    }

    @Transactional
    public JiraIssueResponse createOrLinkIssue(Long ticketId, CreateJiraIssueRequest request, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        // Check if Jira link already exists
        Optional<IntegrationLink> existing = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA");
        if (existing.isPresent()) {
            IntegrationLink link = existing.get();
            return new JiraIssueResponse(link.getExternalId(), link.getExternalKey(), link.getExternalUrl(), link.getSyncStatus());
        }

        String idempotencyKey = "JIRA-" + ticket.getTicketNumber();

        try {
            JiraIssueResponse response = jiraClient.createIssue(ticket, request, idempotencyKey);
            IntegrationLink link = new IntegrationLink(ticket, "JIRA", response.externalId(), response.externalKey(), response.externalUrl());
            linkRepository.save(link);
            log.info("Successfully linked Jira issue [{}] to ticket [{}]", response.externalKey(), ticket.getTicketNumber());
            return response;
        } catch (Exception ex) {
            log.error("Jira creation failed for ticket [{}] - recording dead-letter failure without blocking workflow: {}",
                    ticket.getTicketNumber(), ex.getMessage());

            String payload = String.format("{\"projectKey\":\"%s\",\"issueType\":\"%s\"}",
                    request.projectKey(), request.issueType());
            retryService.recordFailure(ticket, "JIRA", "CREATE", payload, ex.getMessage());

            return new JiraIssueResponse("PENDING", "PENDING", null, "FAILED_QUEUED_FOR_RETRY");
        }
    }
}
