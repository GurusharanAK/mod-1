package com.org.dos.support.integration.service;

import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

/**
 * Resolves synchronization conflicts when inbound Jira/Azure DevOps webhooks report external
 * updates that differ from the local Module 01 ticket state.
 * Strategies: MODULE_01_WINS, EXTERNAL_WINS, LATEST_WINS.
 * Traceability: FR-22, FR-23, §8, P1 §3.4
 */
@Service
public class IntegrationConflictResolver {

    private static final Logger log = LoggerFactory.getLogger(IntegrationConflictResolver.class);

    private final DynamicConfigService dynamicConfigService;
    private final TicketStateMachineService stateMachineService;
    private final IntegrationLinkRepository linkRepository;
    private final AuditService auditService;
    private final String defaultStrategy;

    @Autowired
    public IntegrationConflictResolver(
            @Autowired(required = false) DynamicConfigService dynamicConfigService,
            TicketStateMachineService stateMachineService,
            IntegrationLinkRepository linkRepository,
            @Autowired(required = false) AuditService auditService,
            @Value("${dos.integrations.conflict-strategy:MODULE_01_WINS}") String defaultStrategy) {
        this.dynamicConfigService = dynamicConfigService;
        this.stateMachineService = stateMachineService;
        this.linkRepository = linkRepository;
        this.auditService = auditService;
        this.defaultStrategy = defaultStrategy;
    }

    @Transactional
    public boolean resolveAndApplyExternalStatus(
            IntegrationLink link,
            Ticket ticket,
            TicketStatus externalStatus,
            Instant externalUpdatedAt,
            User systemActor,
            String reason) {

        if (externalStatus == null || ticket.getStatus() == externalStatus) {
            link.setSyncStatus("SYNCHRONIZED");
            link.setLastSyncAt(Instant.now());
            linkRepository.save(link);
            return false;
        }

        String strategy = resolveStrategy();
        boolean applyExternal = switch (strategy) {
            case "EXTERNAL_WINS" -> true;
            case "LATEST_WINS" -> externalUpdatedAt != null
                    && (ticket.getUpdatedAt() == null || externalUpdatedAt.isAfter(ticket.getUpdatedAt()));
            default -> false; // MODULE_01_WINS
        };

        if (!applyExternal) {
            log.info("Conflict strategy [{}] kept local status [{}] over external [{}] for ticket [{}]",
                    strategy, ticket.getStatus(), externalStatus, ticket.getTicketNumber());
            link.setSyncStatus("CONFLICT_LOCAL_KEPT");
            link.setLastSyncAt(Instant.now());
            linkRepository.save(link);
            recordAudit(ticket, "INTEGRATION_CONFLICT_LOCAL_KEPT", strategy, link.getSystemType(), externalStatus.name());
            return false;
        }

        try {
            stateMachineService.systemTransition(ticket, externalStatus, systemActor, "INTEGRATION", reason);
            link.setSyncStatus("SYNCHRONIZED");
            link.setLastSyncAt(Instant.now());
            linkRepository.save(link);
            recordAudit(ticket, "INTEGRATION_CONFLICT_EXTERNAL_APPLIED", strategy, link.getSystemType(), externalStatus.name());
            return true;
        } catch (Exception ex) {
            log.warn("External status [{}] rejected by state machine for ticket [{}]: {}",
                    externalStatus, ticket.getTicketNumber(), ex.getMessage());
            link.setSyncStatus("CONFLICT_REJECTED");
            link.setLastSyncAt(Instant.now());
            linkRepository.save(link);
            return false;
        }
    }

    private String resolveStrategy() {
        if (dynamicConfigService != null) {
            return dynamicConfigService.getString("integrations.conflict.strategy", defaultStrategy).trim().toUpperCase();
        }
        return defaultStrategy != null ? defaultStrategy.trim().toUpperCase() : "MODULE_01_WINS";
    }

    private void recordAudit(Ticket ticket, String action, String strategy, String system, String externalStatus) {
        if (auditService != null) {
            auditService.logEvent(
                    "TICKET",
                    ticket.getTicketNumber(),
                    action,
                    system,
                    "INTEGRATION",
                    null,
                    Map.of("strategy", strategy, "externalStatus", externalStatus,
                            "localStatus", ticket.getStatus().name())
            );
        }
    }
}
