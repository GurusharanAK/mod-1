package com.org.dos.support.integration.jira.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.jira.client.JiraClient;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.jira.dto.ResolvedJiraCredentials;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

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

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private UserJiraConnectionService userJiraConnectionService;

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

    public JiraIssueResponse createOrLinkIssue(Long ticketId, CreateJiraIssueRequest request, User actor) {
        JiraCreatePrep prep = runInRequiredTx(() -> {
            Ticket ticket = ticketRepository.findById(ticketId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

            Optional<IntegrationLink> existing = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA");
            if (existing.isPresent()) {
                IntegrationLink link = existing.get();
                return new JiraCreatePrep(null,
                        new JiraIssueResponse(link.getExternalId(), link.getExternalKey(), link.getExternalUrl(), link.getSyncStatus()),
                        null, null, null);
            }

            ResolvedJiraCredentials userCreds = null;
            if (userJiraConnectionService != null && actor != null) {
                userCreds = userJiraConnectionService.getDecryptedCredentials(actor.getId()).orElse(null);
                boolean isResolverOnly = actor.getRoles().contains(Role.ROLE_RESOLVER)
                        && !actor.getRoles().contains(Role.ROLE_ADMINISTRATOR);
                if (isResolverOnly && userCreds == null) {
                    throw new BusinessException(ErrorCode.JIRA_ACCOUNT_NOT_LINKED,
                            "Link your Jira account in your profile before creating or linking Jira issues.");
                }
            }

            String assigneeAccountId = null;
            if (userJiraConnectionService != null && ticket.getAssignedUser() != null) {
                assigneeAccountId = userJiraConnectionService.getJiraAccountId(ticket.getAssignedUser().getId())
                        .orElse(null);
            }

            materializeTicketForClient(ticket);
            return new JiraCreatePrep(ticket, null, "JIRA-" + ticket.getTicketNumber(), userCreds, assigneeAccountId);
        });

        if (prep.existingResponse() != null) {
            return prep.existingResponse();
        }

        JiraIssueResponse response = null;
        Exception dispatchError = null;
        try {
            response = jiraClient.createIssue(
                    prep.ticket(), request, prep.idempotencyKey(), prep.userCreds(), prep.assigneeAccountId());
        } catch (Exception ex) {
            dispatchError = ex;
        }

        final JiraIssueResponse finalResponse = response;
        final Exception finalError = dispatchError;
        return runInRequiredTx(() -> {
            Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
            if (finalError == null) {
                IntegrationLink link = new IntegrationLink(managedTicket, "JIRA",
                        finalResponse.externalId(), finalResponse.externalKey(), finalResponse.externalUrl());
                linkRepository.save(link);
                if (auditService != null) {
                    auditService.logEvent("TICKET", managedTicket.getTicketNumber(), "JIRA_ISSUE_LINKED",
                            actor != null ? actor.getUsername() : "SYSTEM", actor != null ? "USER" : "INTEGRATION",
                            actor != null ? actor.getRoles().toString() : null,
                            Map.of("externalKey", finalResponse.externalKey(), "externalId", finalResponse.externalId()));
                }
                log.info("Successfully linked Jira issue [{}] to ticket [{}]",
                        finalResponse.externalKey(), managedTicket.getTicketNumber());
                return finalResponse;
            } else {
                log.error("Jira creation failed for ticket [{}] - recording dead-letter failure without blocking workflow: {}",
                        managedTicket.getTicketNumber(), finalError.getMessage());

                String payload = serializePayload(Map.of(
                        "projectKey", request.projectKey() != null ? request.projectKey() : "DOS",
                        "issueType", request.issueType() != null ? request.issueType() : "Bug",
                        "summary", request.summary() != null ? request.summary() : managedTicket.getTitle()
                ));
                retryService.recordFailure(managedTicket, "JIRA", "CREATE", payload, finalError.getMessage());
                if (auditService != null) {
                    auditService.logFailureEvent("TICKET", managedTicket.getTicketNumber(), "JIRA_LINK_FAILED",
                            actor != null ? actor.getUsername() : "SYSTEM", "INTEGRATION", null,
                            Map.of("error", finalError.getMessage() != null ? finalError.getMessage() : "unknown"));
                }

                return new JiraIssueResponse("PENDING", "PENDING", null, "FAILED_QUEUED_FOR_RETRY");
            }
        });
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

    public void syncStatusToExternal(Long ticketId, User actor) {
        JiraSyncPrep prep = runInRequiredTx(() -> {
            Ticket ticket = ticketRepository.findById(ticketId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

            IntegrationLink link = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA")
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                            "No Jira link found for ticket: " + ticketId));

            materializeTicketForClient(ticket);
            link.getId();
            link.getExternalId();
            link.getExternalKey();
            return new JiraSyncPrep(ticket, link);
        });

        Exception syncError = null;
        try {
            jiraClient.syncStatus(prep.link(), prep.ticket());
        } catch (Exception ex) {
            syncError = ex;
        }

        final Exception finalError = syncError;
        runInRequiredTx(() -> {
            Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
            IntegrationLink managedLink = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA")
                    .orElse(prep.link());
            if (finalError == null) {
                managedLink.setSyncStatus("SYNCHRONIZED");
                managedLink.setLastSyncAt(Instant.now());
                linkRepository.save(managedLink);
            } else {
                retryService.recordFailure(managedTicket, "JIRA", "SYNC_STATUS",
                        serializePayload(Map.of(
                                "externalKey", managedLink.getExternalKey(),
                                "status", managedTicket.getStatus().name())),
                        finalError.getMessage());
                managedLink.setSyncStatus("SYNC_PENDING_RETRY");
                linkRepository.save(managedLink);
            }
            return null;
        });
    }

    public void postDeadlineNotification(Ticket ticket, String message) {
        if (ticket == null || ticket.getId() == null) {
            return;
        }
        Optional<IntegrationLink> linkOpt = linkRepository.findByTicketIdAndSystemType(ticket.getId(), "JIRA");
        if (linkOpt.isEmpty()) {
            return;
        }
        String assigneeAccountId = null;
        if (userJiraConnectionService != null && ticket.getAssignedUser() != null) {
            assigneeAccountId = userJiraConnectionService.getJiraAccountId(ticket.getAssignedUser().getId()).orElse(null);
        }
        jiraClient.postDeadlineNotification(linkOpt.get().getExternalKey(), assigneeAccountId, message);
    }

    private <T> T runInRequiredTx(Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        return template.execute(status -> action.get());
    }

    private void materializeTicketForClient(Ticket ticket) {
        ticket.getId();
        ticket.getTicketNumber();
        ticket.getTitle();
        ticket.getDescription();
        ticket.getPriority();
        ticket.getStatus();
        ticket.getDepartmentId();
        ticket.getAssignedTeam();
    }

    private record JiraCreatePrep(
            Ticket ticket,
            JiraIssueResponse existingResponse,
            String idempotencyKey,
            ResolvedJiraCredentials userCreds,
            String assigneeAccountId) {}

    private record JiraSyncPrep(Ticket ticket, IntegrationLink link) {}

    private String serializePayload(Map<String, Object> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            return "{}";
        }
    }
}
