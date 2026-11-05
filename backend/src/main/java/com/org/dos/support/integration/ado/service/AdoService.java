package com.org.dos.support.integration.ado.service;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.ado.client.AzureDevOpsClient;
import com.org.dos.support.integration.ado.dto.AdoWorkItemResponse;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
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

/**
 * Service coordinating Azure DevOps work item creation and synchronization.
 * Follows the non-blocking failure rule (§8, FR-23).
 */
@Service
public class AdoService {

    private static final Logger log = LoggerFactory.getLogger(AdoService.class);

    private final TicketRepository ticketRepository;
    private final IntegrationLinkRepository linkRepository;
    private final AzureDevOpsClient adoClient;
    private final IntegrationRetryService retryService;

    public AdoService(
            TicketRepository ticketRepository,
            IntegrationLinkRepository linkRepository,
            AzureDevOpsClient adoClient,
            IntegrationRetryService retryService) {
        this.ticketRepository = ticketRepository;
        this.linkRepository = linkRepository;
        this.adoClient = adoClient;
        this.retryService = retryService;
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
            log.info("Successfully linked Azure DevOps work item [{}] to ticket [{}]", response.externalKey(), ticket.getTicketNumber());
            return response;
        } catch (Exception ex) {
            log.error("Azure DevOps work item creation failed for ticket [{}] - recording dead-letter failure: {}",
                    ticket.getTicketNumber(), ex.getMessage());

            String payload = String.format("{\"project\":\"%s\",\"workItemType\":\"%s\"}",
                    request.project(), request.workItemType());
            retryService.recordFailure(ticket, "AZURE_DEVOPS", "CREATE", payload, ex.getMessage());

            return new AdoWorkItemResponse("PENDING", "PENDING", null, "FAILED_QUEUED_FOR_RETRY");
        }
    }
}
