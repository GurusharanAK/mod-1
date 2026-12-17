package com.org.dos.support.integration.jira.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.jira.client.JiraClient;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.jira.dto.ResolvedJiraCredentials;
import com.org.dos.support.integration.jira.model.UserJiraConnection;
import com.org.dos.support.integration.jira.repository.UserJiraConnectionRepository;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

    @Autowired(required = false)
    private DepartmentRepository departmentRepository;

    @Autowired(required = false)
    private UserRepository userRepository;

    @Autowired(required = false)
    private UserJiraConnectionRepository userJiraConnectionRepository;

    @Autowired(required = false)
    private DynamicConfigService dynamicConfigService;

    public void configureAutoNotifyDependencies(
            PlatformTransactionManager transactionManager,
            DepartmentRepository departmentRepository,
            UserRepository userRepository,
            UserJiraConnectionRepository userJiraConnectionRepository,
            DynamicConfigService dynamicConfigService) {
        this.transactionManager = transactionManager;
        this.departmentRepository = departmentRepository;
        this.userRepository = userRepository;
        this.userJiraConnectionRepository = userJiraConnectionRepository;
        this.dynamicConfigService = dynamicConfigService;
    }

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

    /**
     * Automatically creates a Jira issue (if not yet linked) using the shared service account
     * and notifies all linked ROLE_RESOLVER members in the ticket's assigned department.
     * Executes external HTTP strictly outside DB transactions and never throws on failure.
     */
    public void notifyDepartmentOnTicketRouted(Long ticketId) {
        if (ticketId == null) {
            return;
        }
        if (dynamicConfigService != null
                && !dynamicConfigService.getBoolean("jira.auto-notify-on-department-route", true)) {
            log.debug("Automatic Jira department notification is disabled via config for ticketId [{}]", ticketId);
            return;
        }

        DepartmentNotifyPrep prep = runInNewTx(() -> {
            Optional<Ticket> ticketOpt = ticketRepository.findById(ticketId);
            if (ticketOpt.isEmpty()) {
                return null;
            }
            Ticket ticket = ticketOpt.get();
            if (ticket.getDepartmentId() == null || departmentRepository == null) {
                return null;
            }
            Optional<Department> deptOpt = departmentRepository.findById(ticket.getDepartmentId());
            if (deptOpt.isEmpty()) {
                return null;
            }
            Department dept = deptOpt.get();

            Optional<IntegrationLink> existingLink = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA");
            String existingKey = existingLink.map(IntegrationLink::getExternalKey).orElse(null);

            List<String> resolverAccountIds = resolveDepartmentJiraAccountIds(dept);

            String assignedResolverAccountId = null;
            if (ticket.getAssignedUser() != null && userJiraConnectionRepository != null) {
                assignedResolverAccountId = userJiraConnectionRepository.findByUserId(ticket.getAssignedUser().getId())
                        .map(UserJiraConnection::getJiraAccountId)
                        .filter(id -> id != null && !id.isBlank())
                        .orElse(null);
            }

            String projectKey = (dept.getJiraProjectKey() != null && !dept.getJiraProjectKey().isBlank())
                    ? dept.getJiraProjectKey().trim()
                    : (dynamicConfigService != null
                            ? dynamicConfigService.getString("jira.default-project-key", "SUP")
                            : "SUP");

            materializeTicketForClient(ticket);
            ticket.getResolutionDeadline();

            return new DepartmentNotifyPrep(
                    ticket,
                    dept.getCode(),
                    dept.getName(),
                    projectKey,
                    existingKey,
                    resolverAccountIds,
                    assignedResolverAccountId
            );
        });

        if (prep == null) {
            return;
        }

        String issueKey = prep.existingExternalKey();
        boolean isReroute = issueKey != null && !issueKey.isBlank();

        String deadlineText = prep.ticket().getResolutionDeadline() != null
                ? prep.ticket().getResolutionDeadline().toString()
                : "TBD";
        String priorityText = prep.ticket().getPriority() != null
                ? prep.ticket().getPriority().name()
                : "UNSET";
        String actionText = isReroute ? "re-routed to department" : "routed to department";
        String message = String.format(
                "DOS ticket %s (%s) [Priority: %s] %s %s (%s). SLA Resolution Deadline: %s.",
                prep.ticket().getTicketNumber(),
                prep.ticket().getTitle(),
                priorityText,
                actionText,
                prep.departmentName(),
                prep.departmentCode(),
                deadlineText
        );

        if (!isReroute) {
            CreateJiraIssueRequest createReq = new CreateJiraIssueRequest(
                    prep.projectKey(), "Bug", prep.ticket().getTitle());
            try {
                JiraIssueResponse created = jiraClient.createIssue(
                        prep.ticket(),
                        createReq,
                        "JIRA-" + prep.ticket().getTicketNumber(),
                        null,
                        prep.assignedResolverAccountId()
                );
                if (created == null || created.externalKey() == null || created.externalKey().isBlank()) {
                    throw new IllegalStateException("Jira createIssue returned empty externalKey");
                }
                issueKey = created.externalKey();
                final String persistedKey = issueKey;
                runInNewTx(() -> {
                    Optional<IntegrationLink> raceCheck = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA");
                    if (raceCheck.isEmpty()) {
                        Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
                        IntegrationLink link = new IntegrationLink(
                                managedTicket,
                                "JIRA",
                                created.externalId(),
                                persistedKey,
                                created.externalUrl()
                        );
                        linkRepository.save(link);
                        if (auditService != null) {
                            auditService.logEvent(
                                    "TICKET",
                                    managedTicket.getTicketNumber(),
                                    "JIRA_ISSUE_AUTO_CREATED",
                                    "SYSTEM",
                                    "INTEGRATION",
                                    null,
                                    Map.of(
                                            "externalKey", persistedKey,
                                            "externalId", created.externalId() != null ? created.externalId() : "",
                                            "projectKey", prep.projectKey(),
                                            "department", prep.departmentCode()
                                    )
                            );
                        }
                    }
                    return null;
                });
            } catch (Exception ex) {
                log.warn("Auto Jira issue creation failed for ticket [{}] (recorded for retry): {}",
                        prep.ticket().getTicketNumber(), ex.getMessage());
                final String errMsg = ex.getMessage();
                Map<String, Object> retryPayload = new LinkedHashMap<>();
                retryPayload.put("projectKey", prep.projectKey());
                retryPayload.put("issueType", "Bug");
                retryPayload.put("summary", prep.ticket().getTitle() != null ? prep.ticket().getTitle() : "");
                retryPayload.put("department", prep.departmentCode());
                if (prep.assignedResolverAccountId() != null && !prep.assignedResolverAccountId().isBlank()) {
                    retryPayload.put("assignedResolverAccountId", prep.assignedResolverAccountId());
                }
                retryPayload.put("resolverAccountIds", prep.resolverAccountIds());
                retryPayload.put("message", message);
                runInNewTx(() -> {
                    if (retryService != null) {
                        Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
                        retryService.recordFailure(
                                managedTicket,
                                "JIRA",
                                "AUTO_CREATE_AND_NOTIFY",
                                serializePayload(retryPayload),
                                errMsg
                        );
                    }
                    return null;
                });
                return;
            }
        }

        try {
            jiraClient.postDepartmentTicketNotification(issueKey, prep.resolverAccountIds(), message);
        } catch (Exception ex) {
            log.warn("Auto Jira department notification failed for ticket [{}] on issue [{}]: {}",
                    prep.ticket().getTicketNumber(), issueKey, ex.getMessage());
            final String errMsg = ex.getMessage();
            final String finalIssueKey = issueKey;
            Map<String, Object> notifyPayload = new LinkedHashMap<>();
            notifyPayload.put("externalKey", finalIssueKey);
            notifyPayload.put("department", prep.departmentCode());
            notifyPayload.put("resolverAccountIds", prep.resolverAccountIds());
            notifyPayload.put("message", message);
            runInNewTx(() -> {
                if (retryService != null) {
                    Ticket managedTicket = ticketRepository.findById(ticketId).orElse(prep.ticket());
                    retryService.recordFailure(
                            managedTicket,
                            "JIRA",
                            "DEPARTMENT_NOTIFY",
                            serializePayload(notifyPayload),
                            errMsg
                    );
                }
                return null;
            });
        }
    }

    /**
     * Posts a service-account Jira comment mentioning the resolver who accepted ownership
     * if a Jira issue is already linked and the resolver has connected their Jira account.
     */
    public void notifyOwnershipAccepted(Long ticketId, Long acceptingUserId) {
        if (ticketId == null || acceptingUserId == null || userJiraConnectionRepository == null) {
            return;
        }
        OwnershipNotifyPrep prep = runInNewTx(() -> {
            Optional<IntegrationLink> linkOpt = linkRepository.findByTicketIdAndSystemType(ticketId, "JIRA");
            if (linkOpt.isEmpty()) {
                return null;
            }
            Optional<UserJiraConnection> connOpt = userJiraConnectionRepository.findByUserId(acceptingUserId);
            if (connOpt.isEmpty() || connOpt.get().getJiraAccountId() == null || connOpt.get().getJiraAccountId().isBlank()) {
                return null;
            }
            Optional<Ticket> ticketOpt = ticketRepository.findById(ticketId);
            if (ticketOpt.isEmpty()) {
                return null;
            }
            Ticket ticket = ticketOpt.get();
            String actorName = userRepository != null
                    ? userRepository.findById(acceptingUserId).map(User::getFullName).orElse(connOpt.get().getJiraEmail())
                    : connOpt.get().getJiraEmail();
            return new OwnershipNotifyPrep(
                    ticket.getTicketNumber(),
                    ticket.getTitle(),
                    linkOpt.get().getExternalKey(),
                    connOpt.get().getJiraAccountId(),
                    actorName
            );
        });

        if (prep == null) {
            return;
        }

        String body = String.format("DOS ticket %s (%s) ownership accepted by %s.",
                prep.ticketNumber(), prep.title(), prep.actorName());
        try {
            jiraClient.postDepartmentTicketNotification(prep.externalKey(), List.of(prep.accountId()), body);
        } catch (Exception ex) {
            log.warn("Ownership Jira notification failed for ticket [{}] on [{}]: {}",
                    prep.ticketNumber(), prep.externalKey(), ex.getMessage());
            final String errMsg = ex.getMessage();
            runInNewTx(() -> {
                if (retryService != null) {
                    ticketRepository.findById(ticketId).ifPresent(t -> retryService.recordFailure(
                            t,
                            "JIRA",
                            "OWNERSHIP_NOTIFY",
                            serializePayload(Map.of(
                                    "externalKey", prep.externalKey(),
                                    "resolverAccountIds", List.of(prep.accountId()),
                                    "message", body)),
                            errMsg
                    ));
                }
                return null;
            });
        }
    }

    private List<String> resolveDepartmentJiraAccountIds(Department dept) {
        if (dept == null || userRepository == null || userJiraConnectionRepository == null) {
            return List.of();
        }
        List<User> resolvers = userRepository.findActiveByDepartmentAndRole(
                dept.getCode(), dept.getName(), Role.ROLE_RESOLVER);
        if (resolvers == null || resolvers.isEmpty()) {
            return List.of();
        }
        List<Long> userIds = resolvers.stream()
                .map(User::getId)
                .filter(id -> id != null)
                .toList();
        if (userIds.isEmpty()) {
            return List.of();
        }
        Set<String> accountIds = new LinkedHashSet<>();
        for (UserJiraConnection conn : userJiraConnectionRepository.findByUserIdIn(userIds)) {
            if (conn.getJiraAccountId() != null && !conn.getJiraAccountId().isBlank()) {
                accountIds.add(conn.getJiraAccountId().trim());
            }
        }
        return new ArrayList<>(accountIds);
    }

    private <T> T runInRequiredTx(Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        return template.execute(status -> action.get());
    }

    private <T> T runInNewTx(Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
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

    private record DepartmentNotifyPrep(
            Ticket ticket,
            String departmentCode,
            String departmentName,
            String projectKey,
            String existingExternalKey,
            List<String> resolverAccountIds,
            String assignedResolverAccountId) {}

    private record OwnershipNotifyPrep(
            String ticketNumber,
            String title,
            String externalKey,
            String accountId,
            String actorName) {}

    private String serializePayload(Map<String, Object> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            return "{}";
        }
    }
}
