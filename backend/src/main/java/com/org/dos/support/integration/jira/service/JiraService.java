package com.org.dos.support.integration.jira.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.audit.service.AuditService;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Service coordinating Jira issue creation, manual existing-issue linking, and outbound status sync.
 * Follows the critical rule: integration failure does NOT fail or block ticket workflow (§8, FR-22, P1 §3.4).
 */
@Service
public class JiraService {

    private static final Logger log = LoggerFactory.getLogger(JiraService.class);

    private final TicketRepository ticketRepository;
    private final IntegrationLinkRepository linkRepository;
    private final JiraClient jiraClient;
    private final IntegrationRetryService retryService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public JiraService(
            TicketRepository ticketRepository,
            IntegrationLinkRepository linkRepository,
            JiraClient jiraClient,
            IntegrationRetryService retryService) {
        this(ticketRepository, linkRepository, jiraClient, retryService, null, new ObjectMapper());
    }

    public JiraService(
            TicketRepository ticketRepository,
            IntegrationLinkRepository linkRepository,
            JiraClient jiraClient,
            IntegrationRetryService retryService,
            AuditService auditService) {
        this(ticketRepository, linkRepository, jiraClient, retryService, auditService, new ObjectMapper());
    }

    @Autowired
    public JiraService(
            TicketRepository ticketRepository,
            IntegrationLinkRepository linkRepository,
            JiraClient jiraClient,
            IntegrationRetryService retryService,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) ObjectMapper objectMapper) {
        this.ticketRepository = ticketRepository;
        this.linkRepository = linkRepository;
        this.jiraClient = jiraClient;
        this.retryService = retryService;
        this.auditService = auditService;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @Transactional
    public JiraIssueResponse createOrLinkIssue(Long ticketId, CreateJiraIssueRequest request, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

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
            if (auditService != null) {
                auditService.logEvent("TICKET", ticket.getTicketNumber(), "JIRA_ISSUE_LINKED",
                        actor != null ? actor.getUsername() : "SYSTEM", actor != null ? "USER" : "INTEGRATION",
                        actor != null ? actor.getRoles().toString() : null,
                        Map.of("externalKey", response.externalKey(), "externalId", response.externalId()));
            }
            log.info("Successfully linked Jira issue [{}] to ticket [{}]", response.externalKey(), ticket.getTicketNumber());
            return response;
        } catch (Exception ex) {
            log.error("Jira creation failed for ticket [{}] - recording dead-letter failure without blocking workflow: {}",
                    ticket.getTicketNumber(), ex.getMessage());

            String payload = serializePayload(Map.of(
                    "projectKey", request.projectKey() != null ? request.projectKey() : "DOS",
                    "issueType", request.issueType() != null ? request.issueType() : "Bug",
                    "summary", request.summary() != null ? request.summary() : ticket.getTitle()
            ));
            retryService.recordFailure(ticket, "JIRA", "CREATE", payload, ex.getMessage());
            if (auditService != null) {
                auditService.logFailureEvent("TICKET", ticket.getTicketNumber(), "JIRA_LINK_FAILED",
                        actor != null ? actor.getUsername() : "SYSTEM", "INTEGRATION", null,
                        Map.of("error", ex.getMessage() != null ? ex.getMessage() : "unknown"));
            }

            return new JiraIssueResponse("PENDING", "PENDING", null, "FAILED_QUEUED_FOR_RETRY");
        }
    }

    @Transactional
    public JiraIssueResponse linkExistingIssue(Long ticketId, String externalKey, String externalUrl, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        Optional<IntegrationLink> existing = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA");
        if (existing.isPresent()) {
            IntegrationLink link = existing.get();
            return new JiraIssueResponse(link.getExternalId(), link.getExternalKey(), link.getExternalUrl(), link.getSyncStatus());
        }

        String trimmedKey = externalKey.trim();
        IntegrationLink link = new IntegrationLink(ticket, "JIRA", trimmedKey, trimmedKey, externalUrl);
        linkRepository.save(link);

        if (auditService != null) {
            auditService.logEvent("TICKET", ticket.getTicketNumber(), "JIRA_EXISTING_LINKED",
                    actor != null ? actor.getUsername() : "SYSTEM", "USER",
                    actor != null ? actor.getRoles().toString() : null,
                    Map.of("externalKey", trimmedKey));
        }

        return new JiraIssueResponse(link.getExternalId(), link.getExternalKey(), link.getExternalUrl(), link.getSyncStatus());
    }

    @Transactional
    public void syncStatusToExternal(Long ticketId, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        IntegrationLink link = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA")
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "No Jira link found for ticket: " + ticketId));

        try {
            jiraClient.syncStatus(link, ticket);
            link.setSyncStatus("SYNCHRONIZED");
            link.setLastSyncAt(Instant.now());
            linkRepository.save(link);
        } catch (Exception ex) {
            retryService.recordFailure(ticket, "JIRA", "SYNC_STATUS",
                    serializePayload(Map.of("externalKey", link.getExternalKey(), "status", ticket.getStatus().name())),
                    ex.getMessage());
            link.setSyncStatus("SYNC_PENDING_RETRY");
            linkRepository.save(link);
        }
    }

    private String serializePayload(Map<String, Object> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            return "{}";
        }
    }
}
