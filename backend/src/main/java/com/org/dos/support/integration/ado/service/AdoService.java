package com.org.dos.support.integration.ado.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.ado.client.AzureDevOpsClient;
import com.org.dos.support.integration.ado.client.HttpAzureDevOpsClient;
import com.org.dos.support.integration.ado.dto.AdoWorkItemResponse;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Service coordinating Azure DevOps work item creation, manual linking, and outbound sync.
 * Follows the non-blocking failure rule (§8, FR-23, P1 §3.4).
 */
@Service
public class AdoService {

    private static final Logger log = LoggerFactory.getLogger(AdoService.class);

    private final TicketRepository ticketRepository;
    private final IntegrationLinkRepository linkRepository;
    private final AzureDevOpsClient adoClient;
    private final IntegrationRetryService retryService;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public AdoService(
            TicketRepository ticketRepository,
            IntegrationLinkRepository linkRepository,
            AzureDevOpsClient adoClient,
            IntegrationRetryService retryService) {
        this(ticketRepository, linkRepository, adoClient, retryService, null, new ObjectMapper());
    }

    public AdoService(
            TicketRepository ticketRepository,
            IntegrationLinkRepository linkRepository,
            AzureDevOpsClient adoClient,
            IntegrationRetryService retryService,
            AuditService auditService) {
        this(ticketRepository, linkRepository, adoClient, retryService, auditService, new ObjectMapper());
    }

    @Autowired
    public AdoService(
            TicketRepository ticketRepository,
            IntegrationLinkRepository linkRepository,
            AzureDevOpsClient adoClient,
            IntegrationRetryService retryService,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) ObjectMapper objectMapper) {
        this.ticketRepository = ticketRepository;
        this.linkRepository = linkRepository;
        this.adoClient = adoClient;
        this.retryService = retryService;
        this.auditService = auditService;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @Transactional
    public AdoWorkItemResponse createOrLinkWorkItem(Long ticketId, CreateAdoWorkItemRequest request, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        Optional<IntegrationLink> existing = linkRepository.findByTicketIdAndSystemType(ticketId, "AZURE_DEVOPS");
        if (existing.isPresent()) {
            IntegrationLink link = existing.get();
            return new AdoWorkItemResponse(link.getExternalId(), link.getExternalKey(), link.getExternalUrl(), link.getSyncStatus());
        }

        String idempotencyKey = "ADO-" + ticket.getTicketNumber();

        try {
            AdoWorkItemResponse response = adoClient.createWorkItem(ticket, request, idempotencyKey);
            IntegrationLink link = new IntegrationLink(ticket, "AZURE_DEVOPS", response.externalId(), response.externalKey(), response.externalUrl());
            linkRepository.save(link);
            if (auditService != null) {
                auditService.logEvent("TICKET", ticket.getTicketNumber(), "ADO_WORK_ITEM_LINKED",
                        actor != null ? actor.getUsername() : "SYSTEM", actor != null ? "USER" : "INTEGRATION",
                        actor != null ? actor.getRoles().toString() : null,
                        Map.of("externalKey", response.externalKey(), "externalId", response.externalId()));
            }
            log.info("Successfully linked Azure DevOps work item [{}] to ticket [{}]", response.externalKey(), ticket.getTicketNumber());
            return response;
        } catch (Exception ex) {
            log.error("Azure DevOps work item creation failed for ticket [{}] - recording dead-letter failure: {}",
                    ticket.getTicketNumber(), ex.getMessage());

            String payload = serializePayload(Map.of(
                    "project", request.project() != null ? request.project() : "DOS-Platform",
                    "workItemType", request.workItemType() != null ? request.workItemType() : "Bug",
                    "title", request.title() != null ? request.title() : ticket.getTitle()
            ));
            retryService.recordFailure(ticket, "AZURE_DEVOPS", "CREATE", payload, ex.getMessage());
            if (auditService != null) {
                auditService.logFailureEvent("TICKET", ticket.getTicketNumber(), "ADO_LINK_FAILED",
                        actor != null ? actor.getUsername() : "SYSTEM", "INTEGRATION", null,
                        Map.of("error", ex.getMessage() != null ? ex.getMessage() : "unknown"));
            }

            return new AdoWorkItemResponse("PENDING", "PENDING", null, "FAILED_QUEUED_FOR_RETRY");
        }
    }

    @Transactional
    public AdoWorkItemResponse linkExistingWorkItem(Long ticketId, String externalKey, String externalUrl, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        Optional<IntegrationLink> existing = linkRepository.findByTicketIdAndSystemType(ticketId, "AZURE_DEVOPS");
        if (existing.isPresent()) {
            IntegrationLink link = existing.get();
            return new AdoWorkItemResponse(link.getExternalId(), link.getExternalKey(), link.getExternalUrl(), link.getSyncStatus());
        }

        String numericId = HttpAzureDevOpsClient.normalizeNumericWorkItemId(externalKey);
        String storedKey = externalKey.trim().toUpperCase(Locale.ROOT).startsWith("ADO-")
                ? ("ADO-" + numericId)
                : numericId;
        IntegrationLink link = new IntegrationLink(ticket, "AZURE_DEVOPS", numericId, storedKey, externalUrl);
        linkRepository.save(link);

        if (auditService != null) {
            auditService.logEvent("TICKET", ticket.getTicketNumber(), "ADO_EXISTING_LINKED",
                    actor != null ? actor.getUsername() : "SYSTEM", "USER",
                    actor != null ? actor.getRoles().toString() : null,
                    Map.of("externalKey", storedKey));
        }

        return new AdoWorkItemResponse(link.getExternalId(), link.getExternalKey(), link.getExternalUrl(), link.getSyncStatus());
    }

    @Transactional
    public void syncStatusToExternal(Long ticketId, User actor) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        IntegrationLink link = linkRepository.findByTicketIdAndSystemType(ticketId, "AZURE_DEVOPS")
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "No Azure DevOps link found for ticket: " + ticketId));

        try {
            adoClient.syncStatus(link, ticket);
            link.setSyncStatus("SYNCHRONIZED");
            link.setLastSyncAt(Instant.now());
            linkRepository.save(link);
        } catch (Exception ex) {
            retryService.recordFailure(ticket, "AZURE_DEVOPS", "SYNC_STATUS",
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
