package com.org.dos.support.retention.service;

import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.attachment.service.StorageService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.common.lock.DistributedLockService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Daily data-retention scheduler (NFR-11) enforcing configured attachment and closed-ticket
 * retention windows under a Redis distributed lock.
 */
@Component
@ConditionalOnProperty(name = "app.retention.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class DataRetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(DataRetentionScheduler.class);
    private static final String LOCK_KEY = "dos:locks:data-retention";

    private final TicketRepository ticketRepository;
    private final TicketAttachmentRepository attachmentRepository;
    private final StorageService storageService;
    private final DynamicConfigService dynamicConfigService;
    private final AuditService auditService;
    private final DistributedLockService distributedLockService;
    private final PlatformTransactionManager transactionManager;

    public DataRetentionScheduler(
            TicketRepository ticketRepository,
            TicketAttachmentRepository attachmentRepository,
            StorageService storageService,
            DynamicConfigService dynamicConfigService,
            AuditService auditService,
            DistributedLockService distributedLockService) {
        this(ticketRepository, attachmentRepository, storageService, dynamicConfigService,
                auditService, distributedLockService, null);
    }

    @Autowired
    public DataRetentionScheduler(
            TicketRepository ticketRepository,
            TicketAttachmentRepository attachmentRepository,
            StorageService storageService,
            DynamicConfigService dynamicConfigService,
            @Autowired(required = false) AuditService auditService,
            DistributedLockService distributedLockService,
            @Autowired(required = false) PlatformTransactionManager transactionManager) {
        this.ticketRepository = ticketRepository;
        this.attachmentRepository = attachmentRepository;
        this.storageService = storageService;
        this.dynamicConfigService = dynamicConfigService;
        this.auditService = auditService;
        this.distributedLockService = distributedLockService;
        this.transactionManager = transactionManager;
    }

    @Scheduled(cron = "${app.retention.cron:0 0 2 * * *}")
    public void runRetentionJob() {
        distributedLockService.executeWithLock(LOCK_KEY, 5, 300, this::purgeExpiredAttachments);
    }

    public int purgeExpiredAttachments() {
        long attachmentDays = Math.max(1L, dynamicConfigService.getLong("retention.attachment-days", 180L));
        long closedTicketDays = Math.max(1L, dynamicConfigService.getLong("retention.closed-ticket-days", 365L));

        Instant attachmentCutoff = Instant.now().minus(Duration.ofDays(attachmentDays));
        List<Long> attachmentCandidateIds = findClosedTicketIdsBefore(attachmentCutoff);

        int purgedAttachments = 0;
        for (Long ticketId : attachmentCandidateIds) {
            try {
                Integer purgedForTicket = executeInNewTx(false, () -> purgeAttachmentsForTicket(ticketId, attachmentDays));
                if (purgedForTicket != null) {
                    purgedAttachments += purgedForTicket;
                }
            } catch (Exception ex) {
                log.error("Failed attachment retention purge for ticket [{}]: {}", ticketId, ex.getMessage());
            }
        }

        if (purgedAttachments > 0) {
            log.info("DataRetentionScheduler purged {} expired attachments across closed tickets older than {} days",
                    purgedAttachments, attachmentDays);
        }

        Instant closedTicketCutoff = Instant.now().minus(Duration.ofDays(closedTicketDays));
        List<Long> piiCandidateIds = findClosedTicketIdsBefore(closedTicketCutoff);
        int anonymizedTickets = 0;
        for (Long ticketId : piiCandidateIds) {
            try {
                Boolean anonymized = executeInNewTx(false, () -> anonymizeClosedTicketPii(ticketId, closedTicketDays));
                if (Boolean.TRUE.equals(anonymized)) {
                    anonymizedTickets++;
                }
            } catch (Exception ex) {
                log.error("Failed PII retention anonymization for ticket [{}]: {}", ticketId, ex.getMessage());
            }
        }

        if (anonymizedTickets > 0) {
            log.info("DataRetentionScheduler anonymized requester PII on {} closed tickets older than {} days",
                    anonymizedTickets, closedTicketDays);
        }

        return purgedAttachments;
    }

    private List<Long> findClosedTicketIdsBefore(Instant cutoff) {
        return executeInNewTx(true, () -> ticketRepository.findByStatusAndClosedAtLessThanEqual(TicketStatus.CLOSED, cutoff)
                .stream()
                .map(Ticket::getId)
                .toList());
    }

    private int purgeAttachmentsForTicket(Long ticketId, long attachmentDays) {
        Ticket ticket = ticketRepository.findById(ticketId).orElse(null);
        if (ticket == null) {
            return 0;
        }
        List<TicketAttachment> attachments = attachmentRepository.findByTicketId(ticket.getId());
        if (attachments.isEmpty()) {
            return 0;
        }
        int purged = 0;
        for (TicketAttachment attachment : attachments) {
            storageService.deleteFile(attachment.getStorageKey());
            attachmentRepository.delete(attachment);
            purged++;
        }
        if (auditService != null) {
            auditService.logEvent("TICKET", ticket.getTicketNumber(), "RETENTION_ATTACHMENTS_PURGED",
                    "SYSTEM", "SYSTEM", null,
                    Map.of("purgedCount", purged, "retentionDays", attachmentDays));
        }
        return purged;
    }

    private boolean anonymizeClosedTicketPii(Long ticketId, long closedTicketDays) {
        Ticket ticket = ticketRepository.findById(ticketId).orElse(null);
        if (ticket == null || "REDACTED".equals(ticket.getRequesterName())) {
            return false;
        }
        ticket.setRequesterEmpId("REDACTED");
        ticket.setRequesterName("REDACTED");
        ticket.setRequesterEmail("redacted@dos.invalid");
        ticket.setRequesterManager(null);
        ticket.setRequesterPhone(null);
        ticketRepository.save(ticket);

        if (auditService != null) {
            auditService.logEvent("TICKET", ticket.getTicketNumber(), "RETENTION_PII_ANONYMIZED",
                    "SYSTEM", "SYSTEM", null,
                    Map.of("retentionDays", closedTicketDays));
        }
        return true;
    }

    private <T> T executeInNewTx(boolean readOnly, java.util.function.Supplier<T> work) {
        if (transactionManager == null) {
            return work.get();
        }
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        txTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        txTemplate.setReadOnly(readOnly);
        return txTemplate.execute(status -> work.get());
    }
}
