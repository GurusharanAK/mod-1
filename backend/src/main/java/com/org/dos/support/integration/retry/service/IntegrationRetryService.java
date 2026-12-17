package com.org.dos.support.integration.retry.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.common.lock.DistributedLockService;
import com.org.dos.support.integration.ado.client.AzureDevOpsClient;
import com.org.dos.support.integration.ado.dto.AdoWorkItemResponse;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
import com.org.dos.support.integration.assignment.client.AssignmentClient;
import com.org.dos.support.integration.assignment.client.AssignmentDispatchResult;
import com.org.dos.support.integration.jira.client.JiraClient;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.model.FailedIntegration;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.retry.dto.FailedIntegrationResponse;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Service managing failed integration dead-letter queue and exponential backoff
 * retries
 * across Jira, Azure DevOps, and external Assignment System integrations.
 * Traceability: FR-22, FR-23, NFR-07, §8.1, P1 §3.4
 */
@Service
public class IntegrationRetryService {

    private static final Logger log = LoggerFactory.getLogger(IntegrationRetryService.class);
    private static final String LOCK_KEY = "lock:integration:retry-sweep";

    private final FailedIntegrationRepository failedRepository;
    private final JiraClient jiraClient;
    private final AzureDevOpsClient azureDevOpsClient;
    private final AssignmentClient assignmentClient;
    private final IntegrationLinkRepository linkRepository;
    private final TicketStateMachineService stateMachineService;
    private final NotificationService notificationService;
    private final DistributedLockService distributedLockService;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private com.org.dos.support.common.metrics.SupportMetricsService metricsService;

    @Autowired(required = false)
    private PlatformTransactionManager transactionManager;

    public IntegrationRetryService(FailedIntegrationRepository failedRepository) {
        this(failedRepository, null, null, null, null, null, null, null, new ObjectMapper());
    }

    @Autowired
    public IntegrationRetryService(
            FailedIntegrationRepository failedRepository,
            @Autowired(required = false) JiraClient jiraClient,
            @Autowired(required = false) AzureDevOpsClient azureDevOpsClient,
            @Autowired(required = false) AssignmentClient assignmentClient,
            @Autowired(required = false) IntegrationLinkRepository linkRepository,
            @Autowired(required = false) @Lazy TicketStateMachineService stateMachineService,
            @Autowired(required = false) NotificationService notificationService,
            @Autowired(required = false) DistributedLockService distributedLockService,
            @Autowired(required = false) ObjectMapper objectMapper) {
        this.failedRepository = failedRepository;
        this.jiraClient = jiraClient;
        this.azureDevOpsClient = azureDevOpsClient;
        this.assignmentClient = assignmentClient;
        this.linkRepository = linkRepository;
        this.stateMachineService = stateMachineService;
        this.notificationService = notificationService;
        this.distributedLockService = distributedLockService;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    /**
     * Records a failed external integration attempt in the dead-letter queue.
     */
    @Transactional
    public FailedIntegration recordFailure(Ticket ticket, String systemType, String operation, String payloadJson,
            String errorMessage) {
        log.warn("Recording failed integration for ticket [{}] on system [{}] operation [{}]: {}",
                ticket.getTicketNumber(), systemType, operation, errorMessage);
        if (metricsService != null) {
            metricsService.recordIntegrationFailure(systemType);
        }
        FailedIntegration failed = new FailedIntegration(ticket, systemType, operation,
                payloadJson != null ? payloadJson : "{}", errorMessage);
        return failedRepository.save(failed);
    }

    /**
     * Executes scheduled retry sweep for pending failed integrations with
     * distributed lock and exponential backoff.
     * Each item is isolated in its own PROPAGATION_REQUIRES_NEW transaction after
     * outbound HTTP dispatch.
     */
    @Scheduled(fixedDelay = 60000)
    public void processPendingRetries() {
        Runnable sweep = () -> {
            List<Long> pendingIds = fetchPendingRetryIds(Instant.now());
            if (pendingIds.isEmpty()) {
                return;
            }

            log.info("Processing {} pending integration retries...", pendingIds.size());
            for (Long itemId : pendingIds) {
                try {
                    processSingleRetryIsolated(itemId);
                } catch (Exception ex) {
                    log.error("Unexpected error executing retry item [{}]: {}", itemId, ex.getMessage());
                }
            }
        };

        if (distributedLockService != null) {
            distributedLockService.executeWithLock(LOCK_KEY, 0, 55, sweep);
        } else {
            sweep.run();
        }
    }

    private List<Long> fetchPendingRetryIds(Instant now) {
        return runInTx(true, () -> failedRepository.findByIsResolvedFalseAndNextRetryAtLessThanEqual(now)
                .stream()
                .map(FailedIntegration::getId)
                .toList());
    }

    private void processSingleRetryIsolated(Long itemId) {
        RetryPrep prep = runInNewTx(() -> prepareRetryItem(itemId));
        if (prep == null) {
            return;
        }
        if (prep.alreadyExhausted()) {
            return;
        }

        Object dispatchResult = null;
        Exception dispatchError = null;
        try {
            log.info("Retrying integration [{}] system [{}] operation [{}] attempt {}/{}...",
                    prep.itemId(), prep.system(), prep.operation(), prep.nextAttempt(), prep.maxRetries());
            dispatchResult = invokeExternalDispatch(prep);
        } catch (Exception ex) {
            dispatchError = ex;
        }

        final Object finalResult = dispatchResult;
        final Exception finalError = dispatchError;
        runInNewTx(() -> {
            finalizeRetryItem(itemId, prep, finalResult, finalError);
            return null;
        });
    }

    private RetryPrep prepareRetryItem(Long itemId) {
        return prepareRetryItem(itemId, false);
    }

    private RetryPrep prepareRetryItem(Long itemId, boolean manual) {
        FailedIntegration item = failedRepository.findWithTicketById(itemId)
                .or(() -> failedRepository.findById(itemId))
                .orElse(null);
        if (item == null || (!manual && item.isResolved())) {
            return null;
        }
        if (!manual && item.getAttemptCount() >= item.getMaxRetries()) {
            log.error("Failed integration [{}] reached max retries ({}); requires manual resolution.", item.getId(),
                    item.getMaxRetries());
            item.setNextRetryAt(null);
            failedRepository.save(item);
            handleExhaustedRetries(item);
            return new RetryPrep(itemId, null, null, null, null, null, item.getAttemptCount(), item.getMaxRetries(),
                    true);
        }

        Ticket ticket = item.getTicket();
        String system = item.getSystemType() != null ? item.getSystemType().toUpperCase() : "";
        String op = item.getOperation() != null ? item.getOperation().toUpperCase() : "CREATE";
        IntegrationLink existingLink = null;
        if ("SYNC_STATUS".equals(op) && linkRepository != null && ticket != null) {
            String linkSystem = ("ADO".equals(system) || "AZURE_DEVOPS".equals(system)) ? "AZURE_DEVOPS" : system;
            existingLink = linkRepository.findByTicketIdAndSystemType(ticket.getId(), linkSystem).orElse(null);
        }
        if (ticket != null) {
            // Initialize lazy proxy fields within read TX before non-TX external HTTP call
            ticket.getTicketNumber();
            ticket.getTitle();
            ticket.getDescription();
            ticket.getPriority();
            ticket.getStatus();
            ticket.getDepartmentId();
            ticket.getAssignedTeam();
        }
        return new RetryPrep(
                item.getId(),
                system,
                op,
                ticket,
                existingLink,
                item.getPayloadJson(),
                item.getAttemptCount() + 1,
                item.getMaxRetries(),
                false);
    }

    private Object invokeExternalDispatch(RetryPrep prep) {
        String idempotencyKey = "RETRY-" + prep.system() + "-" + prep.itemId() + "-" + prep.nextAttempt();
        Ticket ticket = prep.ticket();
        switch (prep.system()) {
            case "JIRA" -> {
                if (jiraClient == null) {
                    log.debug("No JiraClient bean wired; marking retry [{}] resolved in standalone mode",
                            prep.itemId());
                    return null;
                }
                if ("SYNC_STATUS".equals(prep.operation()) && linkRepository != null) {
                    if (prep.existingLink() == null) {
                        throw new IllegalStateException("No JIRA link found for ticket " + ticket.getTicketNumber());
                    }
                    jiraClient.syncStatus(prep.existingLink(), ticket);
                    return null;
                }
                JsonNode node = parsePayload(prep.payloadJson());
                if ("DEPARTMENT_NOTIFY".equals(prep.operation()) || "OWNERSHIP_NOTIFY".equals(prep.operation())) {
                    String externalKey = node.path("externalKey").asText("");
                    if (externalKey.isBlank() && prep.existingLink() != null) {
                        externalKey = prep.existingLink().getExternalKey();
                    }
                    if (externalKey == null || externalKey.isBlank()) {
                        throw new IllegalStateException("No JIRA issue key available for retry of " + prep.operation());
                    }
                    List<String> accountIds = extractStringList(node.get("resolverAccountIds"));
                    String message = node.path("message").asText("");
                    jiraClient.postDepartmentTicketNotification(externalKey, accountIds, message);
                    return null;
                }
                if ("AUTO_CREATE_AND_NOTIFY".equals(prep.operation())) {
                    List<String> accountIds = extractStringList(node.get("resolverAccountIds"));
                    String message = node.path("message").asText("");
                    if (prep.existingLink() != null && prep.existingLink().getExternalKey() != null
                            && !prep.existingLink().getExternalKey().isBlank()) {
                        jiraClient.postDepartmentTicketNotification(
                                prep.existingLink().getExternalKey(), accountIds, message);
                        return null;
                    }
                    String assignedResolverAccountId = node.path("assignedResolverAccountId").asText("");
                    CreateJiraIssueRequest req = new CreateJiraIssueRequest(
                            node.path("projectKey").asText("SUP"),
                            node.path("issueType").asText("Bug"),
                            node.path("summary").asText(ticket.getTitle()));
                    JiraIssueResponse created = jiraClient.createIssue(
                            ticket,
                            req,
                            idempotencyKey,
                            null,
                            assignedResolverAccountId.isBlank() ? null : assignedResolverAccountId);
                    if (created != null && created.externalKey() != null && !created.externalKey().isBlank()) {
                        jiraClient.postDepartmentTicketNotification(created.externalKey(), accountIds, message);
                    }
                    return created;
                }
                CreateJiraIssueRequest req = new CreateJiraIssueRequest(
                        node.path("projectKey").asText("DOS"),
                        node.path("issueType").asText("Bug"),
                        node.path("summary").asText(ticket.getTitle()));
                return jiraClient.createIssue(ticket, req, idempotencyKey);
            }
            case "AZURE_DEVOPS", "ADO" -> {
                if (azureDevOpsClient == null) {
                    log.debug("No AzureDevOpsClient bean wired; marking retry [{}] resolved in standalone mode",
                            prep.itemId());
                    return null;
                }
                if ("SYNC_STATUS".equals(prep.operation()) && linkRepository != null) {
                    if (prep.existingLink() == null) {
                        throw new IllegalStateException(
                                "No AZURE_DEVOPS link found for ticket " + ticket.getTicketNumber());
                    }
                    azureDevOpsClient.syncStatus(prep.existingLink(), ticket);
                    return null;
                }
                JsonNode node = parsePayload(prep.payloadJson());
                CreateAdoWorkItemRequest req = new CreateAdoWorkItemRequest(
                        node.path("project").asText("DOS"),
                        node.path("workItemType").asText("Bug"),
                        node.path("title").asText(ticket.getTitle()));
                return azureDevOpsClient.createWorkItem(ticket, req, idempotencyKey);
            }
            case "ASSIGNMENT_SYSTEM" -> {
                if (assignmentClient == null) {
                    log.debug("No AssignmentClient bean wired; marking retry [{}] resolved in standalone mode",
                            prep.itemId());
                    return null;
                }
                AssignmentDispatchResult result = assignmentClient.dispatchTicket(ticket, idempotencyKey);
                if (!result.success()) {
                    throw new IllegalStateException(
                            result.message() != null ? result.message() : "Assignment dispatch returned failure");
                }
                return result;
            }
            default -> throw new IllegalStateException("Unsupported integration retry system: " + prep.system());
        }
    }

    private FailedIntegration finalizeRetryItem(Long itemId, RetryPrep prep, Object dispatchResult, Exception dispatchError) {
        return finalizeRetryItem(itemId, prep, dispatchResult, dispatchError, false, null);
    }

    private FailedIntegration finalizeRetryItem(
            Long itemId, RetryPrep prep, Object dispatchResult, Exception dispatchError, boolean manual, User actor) {
        FailedIntegration item = failedRepository.findWithTicketById(itemId)
                .or(() -> failedRepository.findById(itemId))
                .orElse(null);
        if (item == null || (!manual && item.isResolved())) {
            return null;
        }
        item.setAttemptCount(item.getAttemptCount() + 1);
        long backoffMinutes = (long) Math.pow(2, item.getAttemptCount());
        item.setNextRetryAt(Instant.now().plus(Duration.ofMinutes(backoffMinutes)));

        if (dispatchError == null) {
            Ticket ticket = item.getTicket();
            if ("JIRA".equals(prep.system()) && dispatchResult instanceof JiraIssueResponse resp
                    && linkRepository != null && ticket != null
                    && linkRepository.findByTicketIdAndSystemType(ticket.getId(), "JIRA").isEmpty()) {
                linkRepository.save(
                        new IntegrationLink(ticket, "JIRA", resp.externalId(), resp.externalKey(), resp.externalUrl()));
            } else if (("AZURE_DEVOPS".equals(prep.system()) || "ADO".equals(prep.system()))
                    && dispatchResult instanceof AdoWorkItemResponse resp
                    && linkRepository != null && ticket != null
                    && linkRepository.findByTicketIdAndSystemType(ticket.getId(), "AZURE_DEVOPS").isEmpty()) {
                linkRepository.save(new IntegrationLink(ticket, "AZURE_DEVOPS", resp.externalId(), resp.externalKey(),
                        resp.externalUrl()));
            } else if ("ASSIGNMENT_SYSTEM".equals(prep.system())
                    && ticket != null && ticket.getStatus() == TicketStatus.CLASSIFIED && stateMachineService != null) {
                stateMachineService.systemTransition(ticket, TicketStatus.ASSIGNMENT_PENDING, null,
                        "INTEGRATION", "Recovered assignment dispatch moved ticket to ASSIGNMENT_PENDING");
            }
            item.setResolved(true);
            item.setResolvedAt(Instant.now());
            item.setNextRetryAt(null);
            if (manual && actor != null) {
                item.setResolvedBy(actor);
            }
            log.info("Integration retry succeeded for [{}]", item.getId());
        } else {
            log.warn("Integration retry failed for [{}]: {}", item.getId(), dispatchError.getMessage());
            item.setErrorMessage(dispatchError.getMessage() != null ? dispatchError.getMessage()
                    : dispatchError.getClass().getSimpleName());
            if (!manual && item.getAttemptCount() >= item.getMaxRetries()) {
                item.setNextRetryAt(null);
                handleExhaustedRetries(item);
            }
        }
        item = failedRepository.save(item);
        if (item.getTicket() != null) {
            item.getTicket().getId();
            item.getTicket().getTicketNumber();
        }
        return item;
    }

    private List<String> extractStringList(JsonNode arrayNode) {
        List<String> items = new ArrayList<>();
        if (arrayNode != null && arrayNode.isArray()) {
            for (JsonNode elem : arrayNode) {
                if (elem != null && !elem.isNull()) {
                    String val = elem.asText("");
                    if (!val.isBlank()) {
                        items.add(val.trim());
                    }
                }
            }
        }
        return items;
    }

    private <T> T runInNewTx(java.util.function.Supplier<T> action) {
        return runInTx(false, TransactionDefinition.PROPAGATION_REQUIRES_NEW, action);
    }

    private <T> T runInRequiredTx(java.util.function.Supplier<T> action) {
        return runInTx(false, TransactionDefinition.PROPAGATION_REQUIRED, action);
    }

    private <T> T runInTx(boolean readOnly, java.util.function.Supplier<T> action) {
        return runInTx(readOnly, TransactionDefinition.PROPAGATION_REQUIRES_NEW, action);
    }

    private <T> T runInTx(boolean readOnly, int propagationBehavior, java.util.function.Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(propagationBehavior);
        template.setReadOnly(readOnly);
        return template.execute(status -> action.get());
    }

    private record RetryPrep(
            Long itemId,
            String system,
            String operation,
            Ticket ticket,
            IntegrationLink existingLink,
            String payloadJson,
            int nextAttempt,
            int maxRetries,
            boolean alreadyExhausted) {
    }

    /**
     * Manually triggers immediate retry by administrator, even after scheduled
     * retries were exhausted.
     */
    public FailedIntegrationResponse manualRetry(Long id, User actor) {
        RetryPrep prep = runInRequiredTx(() -> {
            RetryPrep loaded = prepareRetryItem(id, true);
            if (loaded == null) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Failed integration not found: " + id);
            }
            return loaded;
        });

        Object dispatchResult = null;
        Exception dispatchError = null;
        try {
            log.info("Retrying integration [{}] system [{}] operation [{}] attempt {}/{}...",
                    prep.itemId(), prep.system(), prep.operation(), prep.nextAttempt(), prep.maxRetries());
            dispatchResult = invokeExternalDispatch(prep);
        } catch (Exception ex) {
            dispatchError = ex;
        }

        final Object finalResult = dispatchResult;
        final Exception finalError = dispatchError;
        return runInRequiredTx(() -> {
            FailedIntegration updated = finalizeRetryItem(id, prep, finalResult, finalError, true, actor);
            return toDto(updated);
        });
    }

    /**
     * Executes real integration retry logic with exponential backoff: 2^attempt
     * minutes.
     */
    private void executeRetry(FailedIntegration item, boolean manual) {
        if (!manual && item.getAttemptCount() >= item.getMaxRetries()) {
            log.error("Failed integration [{}] reached max retries ({}); requires manual resolution.", item.getId(),
                    item.getMaxRetries());
            item.setNextRetryAt(null);
            failedRepository.save(item);
            handleExhaustedRetries(item);
            return;
        }

        item.setAttemptCount(item.getAttemptCount() + 1);
        long backoffMinutes = (long) Math.pow(2, item.getAttemptCount()); // 2, 4, 8, 16...
        item.setNextRetryAt(Instant.now().plus(Duration.ofMinutes(backoffMinutes)));

        try {
            log.info("Retrying integration [{}] system [{}] operation [{}] attempt {}/{}...",
                    item.getId(), item.getSystemType(), item.getOperation(), item.getAttemptCount(),
                    item.getMaxRetries());

            dispatchRetryOperation(item);

            item.setResolved(true);
            item.setResolvedAt(Instant.now());
            item.setNextRetryAt(null);
            log.info("Integration retry succeeded for [{}]", item.getId());
        } catch (Exception ex) {
            log.warn("Integration retry failed for [{}]: {}", item.getId(), ex.getMessage());
            item.setErrorMessage(ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            if (!manual && item.getAttemptCount() >= item.getMaxRetries()) {
                item.setNextRetryAt(null);
                handleExhaustedRetries(item);
            }
        }

        failedRepository.save(item);
    }

    private void dispatchRetryOperation(FailedIntegration item) {
        String system = item.getSystemType() != null ? item.getSystemType().toUpperCase() : "";
        String op = item.getOperation() != null ? item.getOperation().toUpperCase() : "CREATE";
        Ticket ticket = item.getTicket();
        String idempotencyKey = "RETRY-" + system + "-" + item.getId() + "-" + item.getAttemptCount();

        switch (system) {
            case "JIRA" -> {
                if (jiraClient == null) {
                    log.debug("No JiraClient bean wired; marking retry [{}] resolved in standalone mode", item.getId());
                    return;
                }
                if ("SYNC_STATUS".equals(op) && linkRepository != null) {
                    IntegrationLink link = linkRepository.findByTicketIdAndSystemType(ticket.getId(), "JIRA")
                            .orElseThrow(() -> new IllegalStateException(
                                    "No JIRA link found for ticket " + ticket.getTicketNumber()));
                    jiraClient.syncStatus(link, ticket);
                } else {
                    JsonNode node = parsePayload(item.getPayloadJson());
                    CreateJiraIssueRequest req = new CreateJiraIssueRequest(
                            node.path("projectKey").asText("DOS"),
                            node.path("issueType").asText("Bug"),
                            node.path("summary").asText(ticket.getTitle()));
                    JiraIssueResponse resp = jiraClient.createIssue(ticket, req, idempotencyKey);
                    if (linkRepository != null && resp != null
                            && linkRepository.findByTicketIdAndSystemType(ticket.getId(), "JIRA").isEmpty()) {
                        linkRepository.save(new IntegrationLink(ticket, "JIRA", resp.externalId(), resp.externalKey(),
                                resp.externalUrl()));
                    }
                }
            }
            case "AZURE_DEVOPS", "ADO" -> {
                if (azureDevOpsClient == null) {
                    log.debug("No AzureDevOpsClient bean wired; marking retry [{}] resolved in standalone mode",
                            item.getId());
                    return;
                }
                if ("SYNC_STATUS".equals(op) && linkRepository != null) {
                    IntegrationLink link = linkRepository.findByTicketIdAndSystemType(ticket.getId(), "AZURE_DEVOPS")
                            .orElseThrow(() -> new IllegalStateException(
                                    "No AZURE_DEVOPS link found for ticket " + ticket.getTicketNumber()));
                    azureDevOpsClient.syncStatus(link, ticket);
                } else {
                    JsonNode node = parsePayload(item.getPayloadJson());
                    CreateAdoWorkItemRequest req = new CreateAdoWorkItemRequest(
                            node.path("project").asText("DOS"),
                            node.path("workItemType").asText("Bug"),
                            node.path("title").asText(ticket.getTitle()));
                    AdoWorkItemResponse resp = azureDevOpsClient.createWorkItem(ticket, req, idempotencyKey);
                    if (linkRepository != null && resp != null
                            && linkRepository.findByTicketIdAndSystemType(ticket.getId(), "AZURE_DEVOPS").isEmpty()) {
                        linkRepository.save(new IntegrationLink(ticket, "AZURE_DEVOPS", resp.externalId(),
                                resp.externalKey(), resp.externalUrl()));
                    }
                }
            }
            case "ASSIGNMENT_SYSTEM" -> {
                if (assignmentClient == null) {
                    log.debug("No AssignmentClient bean wired; marking retry [{}] resolved in standalone mode",
                            item.getId());
                    return;
                }
                AssignmentDispatchResult result = assignmentClient.dispatchTicket(ticket, idempotencyKey);
                if (!result.success()) {
                    throw new IllegalStateException(
                            result.message() != null ? result.message() : "Assignment dispatch returned failure");
                }
                if (ticket.getStatus() == TicketStatus.CLASSIFIED && stateMachineService != null) {
                    stateMachineService.systemTransition(ticket, TicketStatus.ASSIGNMENT_PENDING, null,
                            "INTEGRATION", "Recovered assignment dispatch moved ticket to ASSIGNMENT_PENDING");
                }
            }
            default -> throw new IllegalStateException("Unsupported integration retry system: " + system);
        }
    }

    private void handleExhaustedRetries(FailedIntegration item) {
        Ticket ticket = item.getTicket();
        if ("ASSIGNMENT_SYSTEM".equalsIgnoreCase(item.getSystemType())
                && ticket != null
                && ticket.getStatus() == TicketStatus.ASSIGNMENT_PENDING
                && stateMachineService != null) {
            stateMachineService.systemTransition(
                    ticket,
                    TicketStatus.MANUAL_TRIAGE,
                    null,
                    "INTEGRATION",
                    "Assignment dispatch exhausted " + item.getMaxRetries() + " retries; routed to MANUAL_TRIAGE");
        }
        if (notificationService != null) {
            notificationService.notifyAdmins(
                    "INTEGRATION_RETRY_EXHAUSTED",
                    ticket,
                    "Integration retry exhausted: " + item.getSystemType(),
                    "Ticket " + (ticket != null ? ticket.getTicketNumber() : "?")
                            + " exhausted retries for " + item.getSystemType() + " (" + item.getOperation() + "): "
                            + item.getErrorMessage());
        }
    }

    private JsonNode parsePayload(String payloadJson) {
        try {
            if (payloadJson == null || payloadJson.isBlank()) {
                return objectMapper.createObjectNode();
            }
            return objectMapper.readTree(payloadJson);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    @Transactional(readOnly = true)
    public Page<FailedIntegrationResponse> getFailedIntegrations(String systemType, Pageable pageable) {
        Page<FailedIntegration> page;
        if (systemType != null && !systemType.isBlank()) {
            page = failedRepository.findBySystemTypeAndIsResolvedFalse(systemType, pageable);
        } else {
            page = failedRepository.findByIsResolvedFalse(pageable);
        }
        return page.map(this::toDto);
    }

    private FailedIntegrationResponse toDto(FailedIntegration item) {
        return new FailedIntegrationResponse(
                item.getId(),
                item.getTicket().getId(),
                item.getTicket().getTicketNumber(),
                item.getSystemType(),
                item.getOperation(),
                item.getErrorMessage(),
                item.getAttemptCount(),
                item.getMaxRetries(),
                item.getNextRetryAt(),
                item.isResolved(),
                item.getCreatedAt());
    }
}
