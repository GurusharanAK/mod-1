package com.org.dos.support.ticket.scheduler;

import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.common.lock.DistributedLockService;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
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

/**
 * Scheduled job executing every 15 minutes to:
 * 1) Auto-close RESOLVED tickets past their 5-business-day autoClosureDeadline (FR-20).
 * 2) Transition PENDING_REQUESTER tickets past configured requester-response timeout back to
 *    IN_PROGRESS (resuming SLA) and alert the assigned resolver (SRS §4.2, P1 §3.3).
 */
@Component
@ConditionalOnProperty(name = "app.sla.auto-close-enabled", havingValue = "true", matchIfMissing = true)
public class AutoCloseScheduler {

    private static final Logger log = LoggerFactory.getLogger(AutoCloseScheduler.class);
    private static final String LOCK_KEY = "dos:locks:auto-close";

    private final TicketRepository ticketRepository;
    private final TicketStateMachineService stateMachineService;
    private final SlaCalculationService slaCalculationService;
    private final DynamicConfigService dynamicConfigService;
    private final NotificationService notificationService;
    private final DistributedLockService distributedLockService;
    private final TransactionTemplate txTemplate;

    public AutoCloseScheduler(
            TicketRepository ticketRepository,
            TicketStateMachineService stateMachineService,
            SlaCalculationService slaCalculationService,
            DynamicConfigService dynamicConfigService,
            NotificationService notificationService,
            DistributedLockService distributedLockService) {
        this(ticketRepository, stateMachineService, slaCalculationService, dynamicConfigService,
                notificationService, distributedLockService, null);
    }

    @Autowired
    public AutoCloseScheduler(
            TicketRepository ticketRepository,
            TicketStateMachineService stateMachineService,
            SlaCalculationService slaCalculationService,
            DynamicConfigService dynamicConfigService,
            @Autowired(required = false) NotificationService notificationService,
            DistributedLockService distributedLockService,
            @Autowired(required = false) PlatformTransactionManager transactionManager) {
        this.ticketRepository = ticketRepository;
        this.stateMachineService = stateMachineService;
        this.slaCalculationService = slaCalculationService;
        this.dynamicConfigService = dynamicConfigService;
        this.notificationService = notificationService;
        this.distributedLockService = distributedLockService;
        if (transactionManager != null) {
            this.txTemplate = new TransactionTemplate(transactionManager);
            this.txTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        } else {
            this.txTemplate = null;
        }
    }

    @Scheduled(fixedDelayString = "${app.sla.auto-close-interval-ms:900000}", initialDelay = 30000)
    public void processAutoCloseAndPendingTimeouts() {
        distributedLockService.executeWithLock(LOCK_KEY, 5, 120, this::runSweep);
    }

    public int runSweep() {
        int processed = 0;
        Instant now = Instant.now();

        // 1. Auto-close RESOLVED tickets past autoClosureDeadline
        List<Ticket> toClose = ticketRepository
                .findByStatusAndAutoClosureDeadlineLessThanEqual(TicketStatus.RESOLVED, now);
        for (Ticket candidate : toClose) {
            try {
                boolean didClose = Boolean.TRUE.equals(inNewTx(() -> {
                    Ticket ticket = ticketRepository.findById(candidate.getId()).orElse(null);
                    if (ticket == null || ticket.getStatus() != TicketStatus.RESOLVED) {
                        return false;
                    }
                    stateMachineService.systemTransition(
                            ticket,
                            TicketStatus.CLOSED,
                            ticket.getRequester(),
                            "SYSTEM",
                            "Auto-closed after 5 business days without requester objection (FR-20)"
                    );
                    if (notificationService != null) {
                        notificationService.notifyTicketEvent(
                                "TICKET_CLOSED",
                                ticket,
                                "Ticket " + ticket.getTicketNumber() + " auto-closed",
                                "Ticket " + ticket.getTicketNumber() + " has been automatically closed."
                        );
                    }
                    return true;
                }));
                if (didClose) processed++;
            } catch (Exception ex) {
                log.warn("Failed to auto-close ticket [{}]: {}", candidate.getTicketNumber(), ex.getMessage());
            }
        }

        // 2. PENDING_REQUESTER timeout -> resume IN_PROGRESS & notify resolver (never auto-close)
        long timeoutHours = dynamicConfigService.getLong("sla.pending-requester-timeout-hours", 72L);
        Instant pendingCutoff = now.minus(Duration.ofHours(timeoutHours));
        List<Ticket> timedOutPending = ticketRepository
                .findByStatusAndPendingRequesterSinceLessThanEqual(TicketStatus.PENDING_REQUESTER, pendingCutoff);
        for (Ticket candidate : timedOutPending) {
            try {
                boolean didResume = Boolean.TRUE.equals(inNewTx(() -> {
                    Ticket ticket = ticketRepository.findById(candidate.getId()).orElse(null);
                    if (ticket == null || ticket.getStatus() != TicketStatus.PENDING_REQUESTER) {
                        return false;
                    }
                    stateMachineService.systemTransition(
                            ticket,
                            TicketStatus.IN_PROGRESS,
                            ticket.getAssignedUser() != null ? ticket.getAssignedUser() : ticket.getRequester(),
                            "SYSTEM",
                            "Requester response timeout (" + timeoutHours + "h) exceeded; resumed IN_PROGRESS (SRS §4.2)"
                    );
                    slaCalculationService.resumeSlaAfterRequesterReply(ticket);
                    if (notificationService != null) {
                        notificationService.notifyTicketEvent(
                                "PENDING_REQUESTER_TIMEOUT",
                                ticket,
                                "Pending requester timeout on " + ticket.getTicketNumber(),
                                "Ticket " + ticket.getTicketNumber() + " returned to IN_PROGRESS after requester timeout."
                        );
                    }
                    return true;
                }));
                if (didResume) processed++;
            } catch (Exception ex) {
                log.warn("Failed to resume timed-out PENDING_REQUESTER ticket [{}]: {}",
                        candidate.getTicketNumber(), ex.getMessage());
            }
        }

        return processed;
    }

    private <T> T inNewTx(java.util.function.Supplier<T> work) {
        if (txTemplate != null) {
            return txTemplate.execute(status -> work.get());
        }
        return work.get();
    }
}
