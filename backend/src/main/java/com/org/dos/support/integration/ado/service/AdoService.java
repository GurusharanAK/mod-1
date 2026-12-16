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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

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

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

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

    public AdoWorkItemResponse createOrLinkWorkItem(Long ticketId, CreateAdoWorkItemRequest request, User actor) {
        AdoCreatePrep prep = runInRequiredTx(() -> {
            Ticket ticket = ticketRepository.findById(ticketId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

            Optional<IntegrationLink> existing = linkRepository.findByTicketIdAndSystemType(ticketId, "AZURE_DEVOPS");
            if (existing.isPresent()) {
                IntegrationLink link = existing.get();
                return new AdoCreatePrep(null,
                        new AdoWorkItemResponse(link.getExternalId(), link.getExternalKey(), link.getExternalUrl(), link.getSyncStatus()),
                        null);
            }

            materializeTicketForClient(ticket);
            return new AdoCreatePrep(ticket, null, "ADO-" + ticket.getTicketNumber());
        });

        if (prep.existingResponse() != null) {
            return prep.existingResponse();
        }

        AdoWorkItemResponse response = null;
        Exception dispatchError = null;
        try {
            response = adoClient.createWorkItem(prep.ticket(), request, prep.idempotencyKey());
        } catch (Exception ex) {
            dispatchError = ex;
        }

        final AdoWorkItemResponse finalResponse = response;
        final Exception finalError = dispatchError;
        return runInRequiredTx(() -> {
            Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
            if (finalError == null) {
                IntegrationLink link = new IntegrationLink(managedTicket, "AZURE_DEVOPS",
                        finalResponse.externalId(), finalResponse.externalKey(), finalResponse.externalUrl());
                linkRepository.save(link);
                if (auditService != null) {
                    auditService.logEvent("TICKET", managedTicket.getTicketNumber(), "ADO_WORK_ITEM_LINKED",
                            actor != null ? actor.getUsername() : "SYSTEM", actor != null ? "USER" : "INTEGRATION",
                            actor != null ? actor.getRoles().toString() : null,
                            Map.of("externalKey", finalResponse.externalKey(), "externalId", finalResponse.externalId()));
                }
                log.info("Successfully linked Azure DevOps work item [{}] to ticket [{}]",
                        finalResponse.externalKey(), managedTicket.getTicketNumber());
                return finalResponse;
            } else {
                log.error("Azure DevOps work item creation failed for ticket [{}] - recording dead-letter failure: {}",
                        managedTicket.getTicketNumber(), finalError.getMessage());

                String payload = serializePayload(Map.of(
                        "project", request.project() != null ? request.project() : "DOS-Platform",
                        "workItemType", request.workItemType() != null ? request.workItemType() : "Bug",
                        "title", request.title() != null ? request.title() : managedTicket.getTitle()
                ));
                retryService.recordFailure(managedTicket, "AZURE_DEVOPS", "CREATE", payload, finalError.getMessage());
                if (auditService != null) {
                    auditService.logFailureEvent("TICKET", managedTicket.getTicketNumber(), "ADO_LINK_FAILED",
                            actor != null ? actor.getUsername() : "SYSTEM", "INTEGRATION", null,
                            Map.of("error", finalError.getMessage() != null ? finalError.getMessage() : "unknown"));
                }

                return new AdoWorkItemResponse("PENDING", "PENDING", null, "FAILED_QUEUED_FOR_RETRY");
            }
        });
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

    public void syncStatusToExternal(Long ticketId, User actor) {
        AdoSyncPrep prep = runInRequiredTx(() -> {
            Ticket ticket = ticketRepository.findById(ticketId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

            IntegrationLink link = linkRepository.findByTicketIdAndSystemType(ticketId, "AZURE_DEVOPS")
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                            "No Azure DevOps link found for ticket: " + ticketId));

            materializeTicketForClient(ticket);
            link.getId();
            link.getExternalId();
            link.getExternalKey();
            return new AdoSyncPrep(ticket, link);
        });

        Exception syncError = null;
        try {
            adoClient.syncStatus(prep.link(), prep.ticket());
        } catch (Exception ex) {
            syncError = ex;
        }

        final Exception finalError = syncError;
        runInRequiredTx(() -> {
            Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
            IntegrationLink managedLink = linkRepository.findByTicketIdAndSystemType(ticketId, "AZURE_DEVOPS")
                    .orElse(prep.link());
            if (finalError == null) {
                managedLink.setSyncStatus("SYNCHRONIZED");
                managedLink.setLastSyncAt(Instant.now());
                linkRepository.save(managedLink);
            } else {
                retryService.recordFailure(managedTicket, "AZURE_DEVOPS", "SYNC_STATUS",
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

    private record AdoCreatePrep(Ticket ticket, AdoWorkItemResponse existingResponse, String idempotencyKey) {}

    private record AdoSyncPrep(Ticket ticket, IntegrationLink link) {}

    private String serializePayload(Map<String, Object> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            return "{}";
        }
    }
}
