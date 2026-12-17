package com.org.dos.support.service.ticket;

import com.org.dos.support.response.AttachmentResponse;
import com.org.dos.support.response.IntegrationLinkSummaryResponse;
import com.org.dos.support.response.TicketCommentResponse;
import com.org.dos.support.response.TicketResponse;
import com.org.dos.support.request.TicketSubmitRequest;
import com.org.dos.support.entity.TicketAttachment;
import com.org.dos.support.service.attachment.AttachmentService;
import com.org.dos.support.service.audit.AuditService;
import com.org.dos.support.entity.User;
import com.org.dos.support.repository.UserRepository;
import com.org.dos.support.security.UserContext;
import com.org.dos.support.security.UserPrincipal;
import com.org.dos.support.exception.BusinessException;
import com.org.dos.support.enums.ErrorCode;
import com.org.dos.support.repository.IntegrationLinkRepository;
import com.org.dos.support.service.notification.NotificationService;
import com.org.dos.support.service.queue.JobQueueService;
import com.org.dos.support.entity.Ticket;
import com.org.dos.support.entity.TicketComment;
import com.org.dos.support.enums.TicketStatus;
import com.org.dos.support.repository.TicketCommentRepository;
import com.org.dos.support.repository.TicketRepository;
import com.org.dos.support.repository.TicketSpecifications;
import com.org.dos.support.entity.Department;
import com.org.dos.support.repository.DepartmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Service managing ticket lifecycle: submission, attachment processing, and retrieval.
 * Traceability: FR-01, FR-02, FR-03, FR-04, FR-28, NFR-04, NFR-14, NFR-16
 */
@Service
public class TicketService {

    private static final Logger log = LoggerFactory.getLogger(TicketService.class);
    private static final String TRIAGE_QUEUE = "queue:ticket:triage";

    private final TicketRepository ticketRepository;
    private final UserRepository userRepository;
    private final TicketNumberGenerator ticketNumberGenerator;
    private final AttachmentService attachmentService;
    private final JobQueueService jobQueueService;
    private final UserContext userContext;
    private final AuditService auditService;
    private final TicketCommentRepository commentRepository;
    private final IntegrationLinkRepository integrationLinkRepository;
    private final NotificationService notificationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.org.dos.support.util.SupportMetricsService metricsService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DepartmentRepository departmentRepository;

    public TicketService(
            TicketRepository ticketRepository,
            UserRepository userRepository,
            TicketNumberGenerator ticketNumberGenerator,
            AttachmentService attachmentService,
            JobQueueService jobQueueService,
            UserContext userContext) {
        this(ticketRepository, userRepository, ticketNumberGenerator, attachmentService,
                jobQueueService, userContext, null, null, null, null);
    }

    public TicketService(
            TicketRepository ticketRepository,
            UserRepository userRepository,
            TicketNumberGenerator ticketNumberGenerator,
            AttachmentService attachmentService,
            JobQueueService jobQueueService,
            UserContext userContext,
            AuditService auditService) {
        this(ticketRepository, userRepository, ticketNumberGenerator, attachmentService,
                jobQueueService, userContext, auditService, null, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public TicketService(
            TicketRepository ticketRepository,
            UserRepository userRepository,
            TicketNumberGenerator ticketNumberGenerator,
            AttachmentService attachmentService,
            JobQueueService jobQueueService,
            UserContext userContext,
            @org.springframework.beans.factory.annotation.Autowired(required = false) AuditService auditService,
            @org.springframework.beans.factory.annotation.Autowired(required = false) TicketCommentRepository commentRepository,
            @org.springframework.beans.factory.annotation.Autowired(required = false) IntegrationLinkRepository integrationLinkRepository,
            @org.springframework.beans.factory.annotation.Autowired(required = false) NotificationService notificationService) {
        this.ticketRepository = ticketRepository;
        this.userRepository = userRepository;
        this.ticketNumberGenerator = ticketNumberGenerator;
        this.attachmentService = attachmentService;
        this.jobQueueService = jobQueueService;
        this.userContext = userContext;
        this.auditService = auditService;
        this.commentRepository = commentRepository;
        this.integrationLinkRepository = integrationLinkRepository;
        this.notificationService = notificationService;
    }

    /**
     * Submit a new ticket with optional visual attachments.
     * Auto-associates immutable requester attributes (FR-03), validates and stores attachments (FR-02, FR-27),
     * and dual-writes to the async triage queue (NFR-04, NFR-16).
     */
    @Transactional
    public TicketResponse submitTicket(TicketSubmitRequest request, MultipartFile[] attachments) {
        // 1. Resolve authenticated user snapshot (FR-03)
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required to submit ticket"));

        User requester = userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Requester account not found"));

        // 2. Generate unique immutable identifier (FR-04)
        String ticketNumber = ticketNumberGenerator.generateTicketNumber();

        // 3. Build Ticket entity with immutable requester snapshot (FR-03)
        Ticket ticket = new Ticket(
                ticketNumber,
                request.getTitle().trim(),
                request.getDescription().trim(),
                request.getSubmissionType(),
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName(),
                requester.getContactPhone()
        );
        ticket.setCategory(request.getCategory());
        ticket.setAffectedService(request.getAffectedService());

        // Save ticket first to acquire primary key ID
        ticket = ticketRepository.save(ticket);
        log.info("Created ticket [{}] for requester [{}]", ticket.getTicketNumber(), requester.getUsername());

        // 4. Process and persist attachments (FR-02, FR-27, NFR-01, F-5A1-01)
        List<TicketAttachment> savedAttachments = List.of();
        List<String> newlyUploadedKeys = new ArrayList<>();
        attachmentService.registerRollbackCompensation(newlyUploadedKeys, ticket.getId());
        try {
            if (attachments != null && attachments.length > 0) {
                savedAttachments = attachmentService.processAndStoreAttachments(ticket, attachments, requester, newlyUploadedKeys);
                ticket = ticketRepository.save(ticket);
            }

            // 5. Dual-Write to Async Queue for AI Triage (NFR-04, NFR-16, FR-05)
            String jobId = "job:triage:" + ticket.getId() + ":" + UUID.randomUUID().toString().substring(0, 8);
            Map<String, Object> queuePayload = Map.of(
                    "jobId", jobId,
                    "ticketId", ticket.getId(),
                    "ticketNumber", ticket.getTicketNumber(),
                    "title", ticket.getTitle(),
                    "description", ticket.getDescription(),
                    "submissionType", ticket.getSubmissionType().name(),
                    "requesterDepartment", ticket.getRequesterDepartment(),
                    "requesterLocation", ticket.getRequesterLocation()
            );
            jobQueueService.enqueue(TRIAGE_QUEUE, jobId, queuePayload);
        } catch (Throwable t) {
            if (!TransactionSynchronizationManager.isSynchronizationActive() && !newlyUploadedKeys.isEmpty()) {
                List<String> keysToClean;
                synchronized (newlyUploadedKeys) {
                    keysToClean = new ArrayList<>(newlyUploadedKeys);
                    newlyUploadedKeys.clear();
                }
                log.warn("Compensating cleanup triggered for ticket [{}] due to post-upload failure: {}",
                        ticket.getTicketNumber(), t.getMessage());
                attachmentService.cleanupOrphanObjects(keysToClean, ticket.getId());
            }
            throw t;
        }

        if (metricsService != null) {
            metricsService.recordTicketSubmitted(ticket.getSubmissionType().name());
        }

        // 6. Audit ticket creation and return immediate acknowledgement response (FR-26, FR-28: p95 < 2s)
        if (auditService != null) {
            auditService.logEvent(
                    "TICKET",
                    ticket.getTicketNumber(),
                    "TICKET_CREATED",
                    requester.getUsername(),
                    "USER",
                    requester.getRoles().toString(),
                    Map.of(
                            "ticketId", ticket.getId(),
                            "submissionType", ticket.getSubmissionType().name(),
                            "status", ticket.getStatus().name()
                    )
            );
        }
        if (notificationService != null) {
            notificationService.notifyTicketEvent(
                    "TICKET_SUBMITTED",
                    ticket,
                    "Ticket " + ticket.getTicketNumber() + " submitted",
                    "Your ticket '" + ticket.getTitle() + "' has been received and queued for triage."
            );
        }
        return toResponse(ticket);
    }

    @Transactional
    public List<AttachmentResponse> addAttachmentsToTicket(Long ticketId, MultipartFile[] files) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found with id: " + ticketId));
        validateTicketReadAccess(ticket);

        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        User uploader = userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "User not found"));

        List<String> uploadedKeys = new ArrayList<>();
        attachmentService.registerRollbackCompensation(uploadedKeys, ticket.getId());
        List<TicketAttachment> added = attachmentService.processAndStoreAttachments(ticket, files, uploader, uploadedKeys);
        ticketRepository.save(ticket);

        if (auditService != null && !added.isEmpty()) {
            auditService.logEvent(
                    "TICKET",
                    ticket.getTicketNumber(),
                    "ATTACHMENT_ADDED",
                    uploader.getUsername(),
                    "USER",
                    uploader.getRoles().toString(),
                    Map.of("count", added.size())
            );
        }
        return mapAttachments(added);
    }

    @Transactional(readOnly = true)
    public TicketResponse getTicketById(Long id) {
        Ticket ticket = ticketRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found with id: " + id));
        validateTicketReadAccess(ticket);
        return toResponse(ticket);
    }

    @Transactional(readOnly = true)
    public TicketResponse getTicketByNumber(String ticketNumber) {
        Ticket ticket = ticketRepository.findByTicketNumber(ticketNumber)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketNumber));
        validateTicketReadAccess(ticket);
        return toResponse(ticket);
    }

    /**
     * Enforces that requesters may only view their own tickets.
     * Administrators, Support Agents, and Resolvers hold authorized staff visibility.
     * Traceability: F-06, Scope 4 (IDOR mitigation)
     */
    public void validateTicketReadAccess(Ticket ticket) {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));

        boolean isStaff = userContext.hasRole("ROLE_ADMINISTRATOR")
                || userContext.hasRole("ROLE_SUPPORT_AGENT")
                || userContext.hasRole("ROLE_RESOLVER");

        if (isStaff) {
            return;
        }

        Long currentUserId = principal.getId();
        boolean isOwner = ticket.getRequester() != null && Objects.equals(ticket.getRequester().getId(), currentUserId);

        if (!isOwner) {
            log.warn("IDOR attempt: User [{}] (ID: {}) denied access to ticket [{}] owned by [{}]",
                    principal.getUsername(), currentUserId, ticket.getTicketNumber(),
                    ticket.getRequester() != null ? ticket.getRequester().getUsername() : "unknown");
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Access denied: you can only view tickets you have submitted");
        }
    }

    @Transactional(readOnly = true)
    public Page<TicketResponse> getMyTickets(Pageable pageable) {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));

        return mapPageToResponses(ticketRepository.findByRequesterIdOrderByCreatedAtDesc(principal.getId(), pageable));
    }

    @Transactional(readOnly = true)
    public Page<TicketResponse> searchMyTickets(TicketSpecifications.SearchCriteria criteria, Pageable pageable) {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));

        TicketSpecifications.SearchCriteria scoped = new TicketSpecifications.SearchCriteria(
                criteria.ticketNumber(),
                principal.getId(),
                criteria.statuses(),
                criteria.departmentId(),
                criteria.priority(),
                criteria.assigneeId(),
                criteria.slaState(),
                criteria.createdFrom(),
                criteria.createdTo(),
                criteria.keyword()
        );
        return mapPageToResponses(ticketRepository.findAll(TicketSpecifications.withCriteria(scoped), pageable));
    }

    @Transactional(readOnly = true)
    public Page<TicketResponse> getTickets(TicketStatus status, Pageable pageable) {
        TicketSpecifications.SearchCriteria criteria = new TicketSpecifications.SearchCriteria(
                null, null, status != null ? List.of(status) : null,
                null, null, null, null, null, null, null
        );
        return searchTickets(criteria, pageable);
    }

    @Transactional(readOnly = true)
    public Page<TicketResponse> searchTickets(TicketSpecifications.SearchCriteria criteria, Pageable pageable) {
        boolean isAdminOrAgent = userContext.hasRole("ROLE_ADMINISTRATOR")
                || userContext.hasRole("ROLE_SUPPORT_AGENT");
        boolean isResolverOnly = !isAdminOrAgent && userContext.hasRole("ROLE_RESOLVER");

        Long effectiveRequesterId = criteria.requesterId();
        if (!isCurrentUserStaff()) {
            UserPrincipal principal = userContext.getCurrentUser()
                    .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
            effectiveRequesterId = principal.getId();
        }
        TicketSpecifications.SearchCriteria enforced = new TicketSpecifications.SearchCriteria(
                criteria.ticketNumber(),
                effectiveRequesterId,
                criteria.statuses(),
                criteria.departmentId(),
                criteria.priority(),
                criteria.assigneeId(),
                criteria.slaState(),
                criteria.createdFrom(),
                criteria.createdTo(),
                criteria.keyword()
        );
        Specification<Ticket> spec = TicketSpecifications.withCriteria(enforced);
        if (isResolverOnly) {
            UserPrincipal principal = userContext.getCurrentUser()
                    .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
            Long resolverUserId = principal.getId();
            Long resolverDeptId = userRepository.findById(resolverUserId)
                    .map(User::getDepartment)
                    .flatMap(this::resolveDepartment)
                    .map(Department::getId)
                    .orElse(null);
            spec = spec.and(TicketSpecifications.withResolverScope(resolverDeptId, resolverUserId));
        }

        return mapPageToResponses(ticketRepository.findAll(spec, pageable));
    }

    public TicketResponse toResponse(Ticket ticket) {
        Department department = null;
        if (departmentRepository != null && ticket.getDepartmentId() != null) {
            department = departmentRepository.findById(ticket.getDepartmentId()).orElse(null);
        }
        return toResponse(ticket, department);
    }

    private TicketResponse toResponse(Ticket ticket, Department department) {
        boolean isStaff = isCurrentUserStaff();

        List<TicketCommentResponse> comments = List.of();
        if (commentRepository != null && ticket.getId() != null) {
            List<TicketComment> rawComments = isStaff
                    ? commentRepository.findByTicketIdOrderByCreatedAtAsc(ticket.getId())
                    : commentRepository.findByTicketIdAndInternalFalseOrderByCreatedAtAsc(ticket.getId());
            comments = rawComments.stream().map(TicketCommentResponse::fromEntity).toList();
        }

        List<IntegrationLinkSummaryResponse> links = List.of();
        if (integrationLinkRepository != null && ticket.getId() != null) {
            links = integrationLinkRepository.findByTicketId(ticket.getId()).stream()
                    .map(IntegrationLinkSummaryResponse::fromEntity)
                    .toList();
        }

        return TicketResponse.fromEntity(ticket, mapAttachments(ticket.getAttachments()), comments, links, department);
    }

    private Page<TicketResponse> mapPageToResponses(Page<Ticket> page) {
        if (page.isEmpty()) {
            return page.map(t -> toResponse(t, null));
        }
        Map<Long, Department> departmentsById = Map.of();
        if (departmentRepository != null) {
            Set<Long> deptIds = page.getContent().stream()
                    .map(Ticket::getDepartmentId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            if (!deptIds.isEmpty()) {
                departmentsById = departmentRepository.findAllById(deptIds).stream()
                        .collect(Collectors.toMap(Department::getId, Function.identity()));
            }
        }
        final Map<Long, Department> deptMap = departmentsById;
        return page.map(ticket -> toResponse(ticket,
                ticket.getDepartmentId() != null ? deptMap.get(ticket.getDepartmentId()) : null));
    }

    private Optional<Department> resolveDepartment(String departmentRef) {
        if (departmentRepository == null || departmentRef == null || departmentRef.isBlank()) {
            return Optional.empty();
        }
        String trimmed = departmentRef.trim();
        Optional<Department> byCode = departmentRepository.findByCodeIgnoreCase(trimmed);
        if (byCode.isPresent()) {
            return byCode;
        }
        String aliasCode = resolveDepartmentAliasCode(trimmed);
        if (aliasCode != null) {
            Optional<Department> byAlias = departmentRepository.findByCodeIgnoreCase(aliasCode);
            if (byAlias.isPresent()) {
                return byAlias;
            }
        }
        Optional<Department> byName = departmentRepository.findByNameIgnoreCase(trimmed);
        if (byName.isPresent()) {
            return byName;
        }
        String nameAliasCode = resolveDepartmentAliasFromName(trimmed);
        if (nameAliasCode != null) {
            Optional<Department> byNameAlias = departmentRepository.findByCodeIgnoreCase(nameAliasCode);
            if (byNameAlias.isPresent()) {
                return byNameAlias;
            }
            String secondaryAlias = resolveDepartmentAliasCode(nameAliasCode);
            if (secondaryAlias != null) {
                return departmentRepository.findByCodeIgnoreCase(secondaryAlias);
            }
        }
        return Optional.empty();
    }

    private static String resolveDepartmentAliasCode(String value) {
        return switch (value.toUpperCase(Locale.ROOT)) {
            case "PLATFORM_ENGINEERING" -> "ENG_CORE";
            case "ENG_CORE" -> "PLATFORM_ENGINEERING";
            case "HR_FACILITIES" -> "HR_OPS";
            case "HR_OPS" -> "HR_FACILITIES";
            default -> null;
        };
    }

    private static String resolveDepartmentAliasFromName(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        if (normalized.equals("hr & facilities") || normalized.equals("hr operations")) {
            return "HR_OPS";
        }
        if (normalized.equals("engineering / platform core")) {
            return "ENG_CORE";
        }
        return null;
    }

    private boolean isCurrentUserStaff() {
        return userContext.hasRole("ROLE_ADMINISTRATOR")
                || userContext.hasRole("ROLE_SUPPORT_AGENT")
                || userContext.hasRole("ROLE_RESOLVER");
    }

    public List<AttachmentResponse> mapAttachments(List<TicketAttachment> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return List.of();
        }
        return attachments.stream()
                .map(a -> AttachmentResponse.fromEntity(a, attachmentService.getDownloadUrl(a)))
                .toList();
    }
}
