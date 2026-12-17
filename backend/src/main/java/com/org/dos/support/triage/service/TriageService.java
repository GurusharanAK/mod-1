package com.org.dos.support.triage.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.admin.model.RoutingRule;
import com.org.dos.support.admin.repository.RoutingRuleRepository;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.integration.jira.service.JiraService;
import com.org.dos.support.queue.service.JobQueueService;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.sla.service.SlaPolicyDocumentService;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.service.TicketService;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import com.org.dos.support.triage.client.TransientTriageException;
import com.org.dos.support.triage.client.TriageClient;
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.dto.TriageDetailsResponse;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.model.TicketAiOverride;
import com.org.dos.support.triage.model.TicketAiTriage;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.repository.TicketAiOverrideRepository;
import com.org.dos.support.triage.repository.TicketAiTriageRepository;
import com.org.dos.support.triage.safety.PromptSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Service orchestrating AI ticket triage (executing external LLM HTTP calls outside DB transactions),
 * dynamic confidence threshold evaluation, SLA matching, manual triage routing, and post-classification
 * assignment queue dispatch.
 * Traceability: FR-05..FR-10, FR-29, FR-31, P1 §3.2
 */
@Service
public class TriageService {

    private static final Logger log = LoggerFactory.getLogger(TriageService.class);
    public static final String ASSIGNMENT_QUEUE = "queue:assignment:dispatch";

    private static final Map<String, String> DEPARTMENT_CODE_ALIASES = Map.of(
            "ENG_CORE", "PLATFORM_ENGINEERING",
            "PLATFORM_ENGINEERING", "ENG_CORE",
            "HR_OPS", "HR_FACILITIES",
            "HR_FACILITIES", "HR_OPS"
    );

    private final TicketRepository ticketRepository;
    private final DepartmentRepository departmentRepository;
    private final TicketAiTriageRepository triageRepository;
    private final TicketAiOverrideRepository overrideRepository;
    private final TriageClient triageClient;
    private final TicketService ticketService;
    private final ObjectMapper objectMapper;
    private final SlaCalculationService slaCalculationService;
    private final TicketStateMachineService stateMachineService;
    private final AuditService auditService;
    private final DynamicConfigService dynamicConfigService;
    private final RoutingRuleRepository routingRuleRepository;
    private final PromptSanitizer promptSanitizer;
    private final JobQueueService jobQueueService;
    private final NotificationService notificationService;
    private final TransactionTemplate transactionTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.org.dos.support.common.metrics.SupportMetricsService metricsService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SlaPolicyDocumentService slaPolicyDocumentService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private JiraService jiraService;

    public void setSlaPolicyDocumentService(SlaPolicyDocumentService slaPolicyDocumentService) {
        this.slaPolicyDocumentService = slaPolicyDocumentService;
    }

    public void setJiraService(JiraService jiraService) {
        this.jiraService = jiraService;
    }

    @Value("${dos.triage.ai.confidence-threshold:0.75}")
    private BigDecimal confidenceThreshold = new BigDecimal("0.75");

    @Value("${dos.triage.ai.prompt-version:v1.1.0}")
    private String promptVersion = "v1.1.0";

    public TriageService(
            TicketRepository ticketRepository,
            DepartmentRepository departmentRepository,
            TicketAiTriageRepository triageRepository,
            TicketAiOverrideRepository overrideRepository,
            TriageClient triageClient,
            TicketService ticketService,
            ObjectMapper objectMapper,
            SlaCalculationService slaCalculationService) {
        this(ticketRepository, departmentRepository, triageRepository, overrideRepository,
                triageClient, ticketService, objectMapper, slaCalculationService,
                null, null, null, null, null, null, null, null);
    }

    public TriageService(
            TicketRepository ticketRepository,
            DepartmentRepository departmentRepository,
            TicketAiTriageRepository triageRepository,
            TicketAiOverrideRepository overrideRepository,
            TriageClient triageClient,
            TicketService ticketService,
            ObjectMapper objectMapper,
            SlaCalculationService slaCalculationService,
            TicketStateMachineService stateMachineService,
            AuditService auditService) {
        this(ticketRepository, departmentRepository, triageRepository, overrideRepository,
                triageClient, ticketService, objectMapper, slaCalculationService,
                stateMachineService, auditService, null, null, null, null, null, null);
    }

    @Autowired
    public TriageService(
            TicketRepository ticketRepository,
            DepartmentRepository departmentRepository,
            TicketAiTriageRepository triageRepository,
            TicketAiOverrideRepository overrideRepository,
            TriageClient triageClient,
            TicketService ticketService,
            ObjectMapper objectMapper,
            SlaCalculationService slaCalculationService,
            @Lazy @Autowired(required = false) TicketStateMachineService stateMachineService,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) DynamicConfigService dynamicConfigService,
            @Autowired(required = false) RoutingRuleRepository routingRuleRepository,
            @Autowired(required = false) PromptSanitizer promptSanitizer,
            @Autowired(required = false) JobQueueService jobQueueService,
            @Autowired(required = false) NotificationService notificationService,
            @Autowired(required = false) PlatformTransactionManager transactionManager) {
        this.ticketRepository = ticketRepository;
        this.departmentRepository = departmentRepository;
        this.triageRepository = triageRepository;
        this.overrideRepository = overrideRepository;
        this.triageClient = triageClient;
        this.ticketService = ticketService;
        this.objectMapper = objectMapper;
        this.slaCalculationService = slaCalculationService;
        this.stateMachineService = stateMachineService;
        this.auditService = auditService;
        this.dynamicConfigService = dynamicConfigService;
        this.routingRuleRepository = routingRuleRepository;
        this.promptSanitizer = promptSanitizer;
        this.jobQueueService = jobQueueService;
        this.notificationService = notificationService;
        this.transactionTemplate = transactionManager != null ? new TransactionTemplate(transactionManager) : null;
    }

    /**
     * Orchestrates AI triage in three phases:
     * 1) Short TX: claim SUBMITTED -> TRIAGE and capture departments/routing/SLA prompt context.
     * 2) Non-transactional external AI classification (no DB connection held).
     * 3) Short TX: persist triage, evaluate threshold, apply SLA, and transition to ASSIGNMENT_PENDING or MANUAL_TRIAGE.
     */
    public TicketAiTriage processTicketTriage(Long ticketId) {
        TriagePrepContext prep = inTx(() -> prepareTriage(ticketId));
        if (prep.existingTriage() != null) {
            return prep.existingTriage();
        }
        if (prep.skip()) {
            return null;
        }

        if (prep.allowedDepartments().isEmpty()) {
            inTx(() -> {
                Ticket t = ticketRepository.findById(ticketId).orElseThrow();
                transitionInternal(t, TicketStatus.MANUAL_TRIAGE, null, "AI_WORKER", "No active departments available");
                return null;
            });
            return null;
        }

        long startNanos = System.nanoTime();
        TriageClassificationResult result;
        String errorMessage = null;
        try {
            if (prep.systemPrompt() != null) {
                result = triageClient.classify(prep.ticketSnapshot(), prep.allowedDepartments(), prep.systemPrompt());
            } else {
                result = triageClient.classify(prep.ticketSnapshot(), prep.allowedDepartments());
            }
        } catch (TransientTriageException transientEx) {
            if (metricsService != null) {
                metricsService.recordAiTriage(java.time.Duration.ofNanos(System.nanoTime() - startNanos), "FAILED");
            }
            log.warn("Transient AI triage failure for ticket [{}]; rethrowing for queue backoff retry: {}",
                    prep.ticketSnapshot().getTicketNumber(), transientEx.getMessage());
            throw transientEx;
        } catch (Exception e) {
            result = null;
            errorMessage = e.getMessage() != null ? e.getMessage() : "AI classification failed";
            log.error("Permanent AI classification error for ticket [{}]: {}. Routing to MANUAL_TRIAGE",
                    prep.ticketSnapshot().getTicketNumber(), errorMessage);
        }

        final TriageClassificationResult finalResult = result;
        final String finalError = errorMessage;
        TicketAiTriage savedTriage = inTx(() -> completeTriage(ticketId, finalResult, finalError, prep.effectivePromptVersion()));
        if (metricsService != null) {
            String outcome = finalError != null
                    ? "FAILED"
                    : (savedTriage != null && savedTriage.isAutoApplied() ? "AUTO_APPLIED" : "MANUAL_TRIAGE");
            metricsService.recordAiTriage(java.time.Duration.ofNanos(System.nanoTime() - startNanos), outcome);
        }
        return savedTriage;
    }

    /**
     * Routes a ticket to MANUAL_TRIAGE after transient AI triage retries exhaust into DEAD_LETTER (H-5).
     */
    public void routeToManualTriageAfterExhaustedRetries(Long ticketId, String errorMessage) {
        inTx(() -> completeTriage(ticketId, null, errorMessage, promptVersion));
    }

    private TriagePrepContext prepareTriage(Long ticketId) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        Optional<TicketAiTriage> existingTriage = triageRepository.findByTicketId(ticketId);
        if (existingTriage.isPresent()) {
            log.info("Ticket [{}] has already been triaged. Returning existing triage record.", ticket.getTicketNumber());
            return new TriagePrepContext(existingTriage.get(), true, null, List.of(), null, promptVersion);
        }

        if (ticket.getStatus() != TicketStatus.SUBMITTED && ticket.getStatus() != TicketStatus.TRIAGE) {
            log.warn("Ticket [{}] is in status {} (not SUBMITTED/TRIAGE); skipping duplicate triage.",
                    ticket.getTicketNumber(), ticket.getStatus());
            return new TriagePrepContext(null, true, null, List.of(), null, promptVersion);
        }

        if (ticket.getStatus() == TicketStatus.SUBMITTED) {
            ticket = transitionInternal(ticket, TicketStatus.TRIAGE, null, "AI_WORKER", "AI triage started");
        }

        List<Department> allowedDepartments = departmentRepository.findByIsActiveTrue();
        List<RoutingRule> routingRules = routingRuleRepository != null
                ? routingRuleRepository.findByActiveTrueOrderByPriorityOrderAsc()
                : List.of();
        String slaSummary = slaCalculationService.getActiveSlaSummary();
        Optional<SlaPolicyDocumentService.ActiveSlaDocumentContext> activeSlaDoc = slaPolicyDocumentService != null
                ? slaPolicyDocumentService.getActiveDocumentContext()
                : Optional.empty();
        String slaDocText = activeSlaDoc.map(SlaPolicyDocumentService.ActiveSlaDocumentContext::extractedText).orElse(null);
        String effectivePromptVersion = activeSlaDoc
                .map(doc -> promptVersion + "+sla-doc-v" + doc.versionNumber())
                .orElse(promptVersion);
        if (effectivePromptVersion.length() > 50) {
            effectivePromptVersion = effectivePromptVersion.substring(0, 50);
        }
        String systemPrompt = promptSanitizer != null
                ? promptSanitizer.buildSystemPrompt(allowedDepartments, routingRules, slaSummary, slaDocText)
                : null;

        // Touch requester inside TX before returning snapshot for non-TX LLM call
        ticket.getRequesterDepartment();
        return new TriagePrepContext(null, false, ticket, allowedDepartments, systemPrompt, effectivePromptVersion);
    }

    private TicketAiTriage completeTriage(
            Long ticketId,
            TriageClassificationResult result,
            String errorMessage,
            String effectivePromptVersion) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        Optional<TicketAiTriage> existingTriage = triageRepository.findByTicketId(ticketId);
        if (existingTriage.isPresent()) {
            return existingTriage.get();
        }

        if (result == null) {
            transitionInternal(ticket, TicketStatus.MANUAL_TRIAGE, null, "AI_WORKER",
                    "AI classification error: " + errorMessage);
            recordAudit(ticket, "AI_TRIAGE_FAILED", "AI_WORKER", "SYSTEM",
                    Map.of("error", errorMessage != null ? errorMessage : "unknown"));
            notifyEvent("MANUAL_TRIAGE_REQUIRED", ticket,
                    "Manual triage required for " + ticket.getTicketNumber(),
                    "AI triage failed: " + errorMessage);
            return null;
        }

        List<Department> allowedDepartments = departmentRepository.findByIsActiveTrue();
        RoutingRule matchedRoutingRule = evaluateRoutingRules(ticket, result);

        Department recommendedDept;
        if (matchedRoutingRule != null) {
            recommendedDept = matchedRoutingRule.getTargetDepartment();
            log.info("Deterministic routing rule [{}] matched ticket [{}]; assigning target department [{}]",
                    matchedRoutingRule.getRuleName(), ticket.getTicketNumber(), recommendedDept.getCode());
        } else {
            recommendedDept = resolveActiveDepartment(result.recommendedDepartmentCode(), allowedDepartments)
                    .orElse(null);
        }

        if (recommendedDept == null) {
            log.warn("AI recommended department '{}' did not match any active department for ticket [{}]; routing to MANUAL_TRIAGE",
                    result.recommendedDepartmentCode(), ticket.getTicketNumber());
            transitionInternal(ticket, TicketStatus.MANUAL_TRIAGE, null, "AI_WORKER",
                    "No matching active department found for code: " + result.recommendedDepartmentCode());
            recordAudit(ticket, "AI_TRIAGE_FAILED", "AI_WORKER", "SYSTEM",
                    Map.of("reason", "unmatched_department",
                            "recommendedDepartment", result.recommendedDepartmentCode() != null ? result.recommendedDepartmentCode() : ""));
            notifyEvent("MANUAL_TRIAGE_REQUIRED", ticket,
                    "Manual triage required for " + ticket.getTicketNumber(),
                    "Recommended department '" + result.recommendedDepartmentCode() + "' is not an active department.");
            ticketRepository.save(ticket);
            return null;
        }

        BigDecimal threshold = resolveConfidenceThreshold();
        boolean isHighConfidence = matchedRoutingRule != null
                || result.confidenceScore().compareTo(threshold) >= 0;

        String effectiveRationale = matchedRoutingRule != null
                ? ((result.rationale() != null && !result.rationale().isBlank())
                        ? result.rationale() + " [Routing rule applied: " + matchedRoutingRule.getRuleName() + "]"
                        : "Deterministic routing rule applied: " + matchedRoutingRule.getRuleName())
                : result.rationale();

        TicketAiTriage triage = new TicketAiTriage(
                ticket,
                result.submissionType(),
                result.category(),
                result.affectedService(),
                recommendedDept,
                result.recommendedPriority(),
                result.confidenceScore(),
                effectiveRationale,
                toJson(result.extractedSymptoms()),
                toJson(result.urgencyIndicators()),
                toJson(result.keywords()),
                triageClient.getModelVersion(),
                effectivePromptVersion != null ? effectivePromptVersion : promptVersion,
                result.rawJson(),
                isHighConfidence
        );
        triage = triageRepository.save(triage);

        if (isHighConfidence) {
            ticket.setDepartmentId(recommendedDept.getId());
            ticket.setAssignedTeam(recommendedDept.getName());
            ticket.setCategory(result.category());
            ticket.setAffectedService(result.affectedService());
            ticket.setPriority(result.recommendedPriority());
            ticket = transitionInternal(ticket, TicketStatus.CLASSIFIED, null, "AI_WORKER",
                    matchedRoutingRule != null
                            ? "Deterministic routing rule applied: " + matchedRoutingRule.getRuleName()
                            : "AI auto-classification completed");

            boolean slaApplied = slaCalculationService.applySlaToTicketIfAvailable(ticket);
            if (!slaApplied) {
                log.warn("No SLA policy/target matched ticket [{}]; routing to MANUAL_TRIAGE (FR-31)",
                        ticket.getTicketNumber());
                transitionInternal(ticket, TicketStatus.MANUAL_TRIAGE, null, "AI_WORKER",
                        "No active SLA policy/target matched classification");
                notifyEvent("MANUAL_TRIAGE_REQUIRED", ticket,
                        "Manual triage required for " + ticket.getTicketNumber(),
                        "No SLA policy matched automatic classification.");
            } else {
                ticket = transitionInternal(ticket, TicketStatus.ASSIGNMENT_PENDING, null, "AI_WORKER",
                        "Classified and queued for assignment dispatch");
                enqueueAssignmentDispatch(ticket);
            }
        } else {
            transitionInternal(ticket, TicketStatus.MANUAL_TRIAGE, null, "AI_WORKER",
                    "AI confidence below threshold (" + result.confidenceScore() + " < " + threshold + ")");
            notifyEvent("MANUAL_TRIAGE_REQUIRED", ticket,
                    "Manual triage required for " + ticket.getTicketNumber(),
                    "AI confidence " + result.confidenceScore() + " below threshold " + threshold);
        }

        ticketRepository.save(ticket);
        if (isHighConfidence) {
            scheduleJiraDepartmentNotification(ticket.getId());
        }
        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("status", ticket.getStatus().name());
        auditDetails.put("confidence", result.confidenceScore());
        auditDetails.put("department", recommendedDept.getCode());
        auditDetails.put("priority", result.recommendedPriority().name());
        if (matchedRoutingRule != null) {
            auditDetails.put("routingRule", matchedRoutingRule.getRuleName());
        }
        recordAudit(ticket, "AI_TRIAGE_COMPLETED", "AI_WORKER", "SYSTEM", auditDetails);
        return triage;
    }

    private Optional<Department> resolveActiveDepartment(String recommendedCode, List<Department> allowedDepartments) {
        if (recommendedCode == null || recommendedCode.isBlank()) {
            return Optional.empty();
        }
        String candidate = recommendedCode.trim();
        String alias = DEPARTMENT_CODE_ALIASES.get(candidate.toUpperCase(Locale.ROOT));

        if (allowedDepartments != null && !allowedDepartments.isEmpty()) {
            Optional<Department> exact = allowedDepartments.stream()
                    .filter(d -> d != null && d.isActive() && d.getCode() != null && d.getCode().equalsIgnoreCase(candidate))
                    .findFirst();
            if (exact.isPresent()) {
                return exact;
            }
            if (alias != null) {
                Optional<Department> aliasMatch = allowedDepartments.stream()
                        .filter(d -> d != null && d.isActive() && d.getCode() != null && d.getCode().equalsIgnoreCase(alias))
                        .findFirst();
                if (aliasMatch.isPresent()) {
                    return aliasMatch;
                }
            }
        }

        Optional<Department> repoExact = departmentRepository.findByCodeIgnoreCase(candidate)
                .filter(Department::isActive);
        if (repoExact.isPresent()) {
            return repoExact;
        }
        if (alias != null) {
            return departmentRepository.findByCodeIgnoreCase(alias)
                    .filter(Department::isActive);
        }
        return Optional.empty();
    }

    private RoutingRule evaluateRoutingRules(Ticket ticket, TriageClassificationResult result) {
        if (routingRuleRepository == null || ticket == null) {
            return null;
        }
        List<RoutingRule> activeRules = routingRuleRepository.findByActiveTrueOrderByPriorityOrderAsc();
        if (activeRules == null || activeRules.isEmpty()) {
            return null;
        }

        String categoryContext = joinNonBlank(
                ticket.getCategory(),
                result != null ? result.category() : null,
                ticket.getAffectedService(),
                result != null ? result.affectedService() : null,
                ticket.getTitle(),
                ticket.getDescription()
        );
        String fullText = joinNonBlank(
                ticket.getTitle(),
                ticket.getDescription(),
                ticket.getCategory(),
                ticket.getAffectedService(),
                result != null ? result.category() : null,
                result != null ? result.affectedService() : null
        );

        for (RoutingRule rule : activeRules) {
            if (rule == null || !rule.isActive()
                    || rule.getTargetDepartment() == null
                    || !rule.getTargetDepartment().isActive()) {
                continue;
            }
            String catPattern = rule.getCategoryPattern() != null ? rule.getCategoryPattern().trim() : "";
            String kwPattern = rule.getKeywordPattern() != null ? rule.getKeywordPattern().trim() : "";

            boolean isWildcardCat = catPattern.isBlank()
                    || "*".equals(catPattern)
                    || "ALL".equalsIgnoreCase(catPattern);
            boolean hasKeywords = !kwPattern.isBlank();

            boolean catMatched = !isWildcardCat && matchesAnyPatternToken(catPattern, categoryContext);
            boolean kwMatched = hasKeywords && matchesAnyPatternToken(kwPattern, fullText);

            boolean matched;
            if (isWildcardCat && hasKeywords) {
                matched = kwMatched;
            } else if (!isWildcardCat && !hasKeywords) {
                matched = catMatched;
            } else if (isWildcardCat) {
                matched = true;
            } else {
                matched = catMatched || kwMatched;
            }

            if (matched) {
                return rule;
            }
        }
        return null;
    }

    private boolean matchesAnyPatternToken(String patternSpec, String text) {
        if (patternSpec == null || patternSpec.isBlank() || text == null || text.isBlank()) {
            return false;
        }
        String lowerText = text.toLowerCase(Locale.ROOT);
        String[] tokens = patternSpec.split("[,|;]");
        for (String rawToken : tokens) {
            String token = rawToken.trim().toLowerCase(Locale.ROOT);
            if (token.isEmpty()) {
                continue;
            }
            if (token.length() <= 3 && token.matches("[a-z0-9]+")) {
                Pattern boundary = Pattern.compile("(?<![a-z0-9])" + Pattern.quote(token) + "(?![a-z0-9])");
                if (boundary.matcher(lowerText).find()) {
                    return true;
                }
            } else if (lowerText.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private String joinNonBlank(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isBlank()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(p.trim());
            }
        }
        return sb.toString();
    }

    @Transactional(readOnly = true)
    public Page<TicketResponse> getManualTriageQueue(Pageable pageable) {
        return ticketRepository.findByStatusOrderByCreatedAtDesc(TicketStatus.MANUAL_TRIAGE, pageable)
                .map(ticketService::toResponse);
    }

    @Transactional(readOnly = true)
    public TriageDetailsResponse getTriageDetails(Long ticketId) {
        TicketAiTriage triage = triageRepository.findByTicketId(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND,
                        "AI triage record not found for ticket: " + ticketId));

        List<TicketAiOverride> overrides = overrideRepository.findByTicketIdOrderByCreatedAtDesc(ticketId);
        return TriageDetailsResponse.fromEntity(triage, overrides);
    }

    @Transactional
    public TicketResponse overrideTriage(Long ticketId, ManualTriageOverrideRequest request, User agent) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        if (ticket.getStatus() != TicketStatus.MANUAL_TRIAGE
                && ticket.getStatus() != TicketStatus.CLASSIFIED
                && ticket.getStatus() != TicketStatus.ASSIGNMENT_PENDING) {
            throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "Triage override is only allowed in MANUAL_TRIAGE, CLASSIFIED, or ASSIGNMENT_PENDING status, current status: "
                            + ticket.getStatus());
        }

        Department newDept = departmentRepository.findById(request.departmentId())
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND,
                        "Department not found: " + request.departmentId()));

        TicketAiTriage triage = triageRepository.findByTicketId(ticketId).orElse(null);

        String prevDept = triage != null && triage.getRecommendedDepartment() != null
                ? triage.getRecommendedDepartment().getCode()
                : (ticket.getAssignedTeam() != null ? ticket.getAssignedTeam() : "NONE");
        if (!Objects.equals(prevDept, newDept.getCode())) {
            overrideRepository.save(new TicketAiOverride(
                    ticket, agent, "DEPARTMENT", prevDept, newDept.getCode(), request.overrideReason()));
        }

        String prevPriority = triage != null && triage.getRecommendedPriority() != null
                ? triage.getRecommendedPriority().name()
                : (ticket.getPriority() != null ? ticket.getPriority().name() : "NONE");
        if (!Objects.equals(prevPriority, request.priority().name())) {
            overrideRepository.save(new TicketAiOverride(
                    ticket, agent, "PRIORITY", prevPriority, request.priority().name(), request.overrideReason()));
        }

        if (request.category() != null && !request.category().isBlank()) {
            String prevCat = triage != null && triage.getRecommendedCategory() != null
                    ? triage.getRecommendedCategory()
                    : (ticket.getCategory() != null ? ticket.getCategory() : "NONE");
            if (!Objects.equals(prevCat, request.category().trim())) {
                overrideRepository.save(new TicketAiOverride(
                        ticket, agent, "CATEGORY", prevCat, request.category().trim(), request.overrideReason()));
            }
            ticket.setCategory(request.category().trim());
        }

        if (request.affectedService() != null && !request.affectedService().isBlank()) {
            String prevSvc = triage != null && triage.getRecommendedAffectedService() != null
                    ? triage.getRecommendedAffectedService()
                    : (ticket.getAffectedService() != null ? ticket.getAffectedService() : "NONE");
            if (!Objects.equals(prevSvc, request.affectedService().trim())) {
                overrideRepository.save(new TicketAiOverride(
                        ticket, agent, "AFFECTED_SERVICE", prevSvc, request.affectedService().trim(), request.overrideReason()));
            }
            ticket.setAffectedService(request.affectedService().trim());
        }

        if (request.submissionType() != null) {
            String prevType = triage != null && triage.getRecommendedType() != null
                    ? triage.getRecommendedType().name()
                    : (ticket.getSubmissionType() != null ? ticket.getSubmissionType().name() : "NONE");
            if (!Objects.equals(prevType, request.submissionType().name())) {
                overrideRepository.save(new TicketAiOverride(
                        ticket, agent, "SUBMISSION_TYPE", prevType, request.submissionType().name(), request.overrideReason()));
            }
            ticket.setSubmissionType(request.submissionType());
        }

        ticket.setDepartmentId(newDept.getId());
        ticket.setAssignedTeam(newDept.getName());
        ticket.setPriority(request.priority());

        if (ticket.getStatus() == TicketStatus.MANUAL_TRIAGE) {
            ticket = transitionInternal(ticket, TicketStatus.CLASSIFIED, agent, "USER",
                    "Manual triage override: " + request.overrideReason());
        }

        boolean slaApplied = slaCalculationService.applySlaToTicketIfAvailable(ticket);
        if (!slaApplied) {
            ticket = transitionInternal(ticket, TicketStatus.MANUAL_TRIAGE, agent, "USER",
                    "No active SLA policy matched overridden classification");
        } else {
            ticket = transitionInternal(ticket, TicketStatus.ASSIGNMENT_PENDING, agent, "USER",
                    "Manual triage override completed; queued for assignment");
            enqueueAssignmentDispatch(ticket);
        }

        ticket = ticketRepository.save(ticket);
        scheduleJiraDepartmentNotification(ticket.getId());
        recordAudit(ticket, "MANUAL_TRIAGE_OVERRIDE", agent.getUsername(), "USER",
                Map.of("department", newDept.getCode(), "priority", request.priority().name(),
                        "reason", request.overrideReason() != null ? request.overrideReason() : ""));

        return ticketService.toResponse(ticket);
    }

    @Transactional
    public TicketResponse confirmAiTriage(Long ticketId, User agent) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        if (ticket.getStatus() != TicketStatus.MANUAL_TRIAGE
                && ticket.getStatus() != TicketStatus.CLASSIFIED
                && ticket.getStatus() != TicketStatus.ASSIGNMENT_PENDING) {
            throw new BusinessException(ErrorCode.ILLEGAL_STATE_TRANSITION,
                    "Triage confirmation is only allowed in MANUAL_TRIAGE, CLASSIFIED, or ASSIGNMENT_PENDING status, current status: "
                            + ticket.getStatus());
        }

        TicketAiTriage triage = triageRepository.findByTicketId(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.AI_TRIAGE_FAILED,
                        "No AI triage recommendation exists to confirm"));

        ticket.setDepartmentId(triage.getRecommendedDepartment().getId());
        ticket.setAssignedTeam(triage.getRecommendedDepartment().getName());
        ticket.setPriority(triage.getRecommendedPriority());
        ticket.setCategory(triage.getRecommendedCategory());
        if (triage.getRecommendedAffectedService() != null) {
            ticket.setAffectedService(triage.getRecommendedAffectedService());
        }

        if (ticket.getStatus() == TicketStatus.MANUAL_TRIAGE) {
            ticket = transitionInternal(ticket, TicketStatus.CLASSIFIED, agent, "USER",
                    "Confirmed AI recommendation");
        }

        boolean slaApplied = slaCalculationService.applySlaToTicketIfAvailable(ticket);
        if (!slaApplied) {
            ticket = transitionInternal(ticket, TicketStatus.MANUAL_TRIAGE, agent, "USER",
                    "No active SLA policy matched confirmed classification");
        } else {
            ticket = transitionInternal(ticket, TicketStatus.ASSIGNMENT_PENDING, agent, "USER",
                    "Confirmed AI triage; queued for assignment");
            enqueueAssignmentDispatch(ticket);
        }

        ticket = ticketRepository.save(ticket);
        scheduleJiraDepartmentNotification(ticket.getId());
        recordAudit(ticket, "MANUAL_TRIAGE_CONFIRMED", agent.getUsername(), "USER",
                Map.of("department", triage.getRecommendedDepartment().getCode(),
                        "priority", triage.getRecommendedPriority().name()));
        return ticketService.toResponse(ticket);
    }

    private BigDecimal resolveConfidenceThreshold() {
        BigDecimal fallback = confidenceThreshold != null ? confidenceThreshold : new BigDecimal("0.75");
        if (dynamicConfigService != null) {
            return dynamicConfigService.getDecimal("ai.triage.confidence-threshold", fallback);
        }
        return fallback;
    }

    private void enqueueAssignmentDispatch(Ticket ticket) {
        if (jobQueueService == null) {
            return;
        }
        try {
            String jobId = "job:assign:" + ticket.getId() + ":" + UUID.randomUUID().toString().substring(0, 8);
            jobQueueService.enqueue(ASSIGNMENT_QUEUE, jobId, Map.of(
                    "jobId", jobId,
                    "ticketId", ticket.getId(),
                    "ticketNumber", ticket.getTicketNumber(),
                    "departmentId", ticket.getDepartmentId() != null ? ticket.getDepartmentId() : 0L,
                    "priority", ticket.getPriority() != null ? ticket.getPriority().name() : "P3"
            ));
        } catch (Exception ex) {
            log.warn("Could not enqueue assignment dispatch job for ticket [{}]: {}",
                    ticket.getTicketNumber(), ex.getMessage());
        }
    }

    private <T> T inTx(java.util.function.Supplier<T> work) {
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> work.get());
        }
        return work.get();
    }

    private Ticket transitionInternal(Ticket ticket, TicketStatus targetStatus, User actor, String actorType, String reason) {
        if (stateMachineService != null) {
            return stateMachineService.systemTransition(ticket, targetStatus, actor, actorType, reason);
        }
        ticket.setStatus(targetStatus);
        return ticketRepository.save(ticket);
    }

    private void recordAudit(Ticket ticket, String action, String actorId, String actorType, Map<String, ?> details) {
        if (auditService != null) {
            auditService.logEvent("TICKET", ticket.getTicketNumber(), action, actorId, actorType, null, details);
        }
    }

    private void notifyEvent(String eventType, Ticket ticket, String subject, String message) {
        if (notificationService != null) {
            notificationService.notifyTicketEvent(eventType, ticket, subject, message);
        }
    }

    private void scheduleJiraDepartmentNotification(Long ticketId) {
        if (jiraService == null || ticketId == null) {
            return;
        }
        Runnable action = () -> {
            try {
                jiraService.notifyDepartmentOnTicketRouted(ticketId);
            } catch (Exception ex) {
                log.warn("Non-blocking Jira department notification failed for ticketId [{}]: {}",
                        ticketId, ex.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private String toJson(List<String> list) {
        if (list == null || list.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(list);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }

    private record TriagePrepContext(
            TicketAiTriage existingTriage,
            boolean skip,
            Ticket ticketSnapshot,
            List<Department> allowedDepartments,
            String systemPrompt,
            String effectivePromptVersion
    ) {}
}
