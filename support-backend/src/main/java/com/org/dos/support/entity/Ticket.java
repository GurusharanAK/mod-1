package com.org.dos.support.entity;

import com.org.dos.support.enums.TicketPriority;
import com.org.dos.support.enums.TicketStatus;
import com.org.dos.support.enums.TicketType;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Core ticket entity for Module 01 (Support & Bug Raising).
 * Features optimistic locking via @Version (NFR-14) and immutable requester snapshot (FR-03).
 * Traceability: FR-01, FR-03, FR-04, FR-13, FR-18, NFR-14
 */
@Entity
@Table(name = "tickets", indexes = {
        @Index(name = "idx_tickets_status", columnList = "status"),
        @Index(name = "idx_tickets_req_id", columnList = "requester_id"),
        @Index(name = "idx_tickets_dept", columnList = "department_id"),
        @Index(name = "idx_tickets_priority", columnList = "priority"),
        @Index(name = "idx_tickets_sla_eval", columnList = "status, response_deadline, resolution_deadline, is_sla_breached")
})
public class Ticket {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ticket_number", nullable = false, unique = true, length = 50)
    private String ticketNumber;

    @Version
    @Column(name = "version", nullable = false)
    private Integer version = 0;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "description", nullable = false, columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "submission_type", nullable = false, length = 50)
    private TicketType submissionType = TicketType.BUG;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 50)
    private TicketStatus status = TicketStatus.SUBMITTED;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "priority", length = 10)
    private TicketPriority priority;

    @Column(name = "category", length = 100)
    private String category;

    @Column(name = "affected_service", length = 100)
    private String affectedService;

    // --- Immutable Requester Snapshot (FR-03) ---
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "requester_id", nullable = false)
    private User requester;

    @Column(name = "requester_emp_id", nullable = false, length = 50)
    private String requesterEmpId;

    @Column(name = "requester_name", nullable = false, length = 150)
    private String requesterName;

    @Column(name = "requester_email", nullable = false, length = 150)
    private String requesterEmail;

    @Column(name = "requester_department", nullable = false, length = 100)
    private String requesterDepartment;

    @Column(name = "requester_location", nullable = false, length = 100)
    private String requesterLocation;

    @Column(name = "requester_manager", length = 150)
    private String requesterManager;

    @Column(name = "requester_phone", length = 30)
    private String requesterPhone;

    // --- Assignment Attributes (FR-11, FR-12) ---
    @Column(name = "department_id")
    private Long departmentId;

    @Column(name = "assigned_team", length = 100)
    private String assignedTeam;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assigned_user_id")
    private User assignedUser;

    @Column(name = "assigned_user_name", length = 150)
    private String assignedUserName;

    @Column(name = "assigned_at")
    private Instant assignedAt;

    // --- SLA Attributes (FR-14, FR-15, FR-16, FR-33) ---
    @Column(name = "sla_policy_id")
    private Long slaPolicyId;

    @Column(name = "response_deadline")
    private Instant responseDeadline;

    @Column(name = "resolution_deadline")
    private Instant resolutionDeadline;

    @Column(name = "first_responded_at")
    private Instant firstRespondedAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "is_sla_at_risk", nullable = false)
    private boolean slaAtRisk = false;

    @Column(name = "is_sla_breached", nullable = false)
    private boolean slaBreached = false;

    @Column(name = "sla_paused_total_seconds", nullable = false)
    private long slaPausedTotalSeconds = 0;

    @Column(name = "sla_last_paused_at")
    private Instant slaLastPausedAt;

    @Column(name = "pending_requester_since")
    private Instant pendingRequesterSince;

    // --- Resolution & Closure (FR-19, FR-20, FR-32, FR-34) ---
    @Column(name = "resolution_summary", columnDefinition = "TEXT")
    private String resolutionSummary;

    @Column(name = "root_cause_category", length = 100)
    private String rootCauseCategory;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "resolver_id")
    private User resolver;

    @Column(name = "reopen_eligible_until")
    private Instant reopenEligibleUntil;

    @Column(name = "auto_closure_deadline")
    private Instant autoClosureDeadline;

    @Column(name = "cancellation_reason", length = 255)
    private String cancellationReason;

    @Column(name = "duplicate_of_ticket_number", length = 30)
    private String duplicateOfTicketNumber;

    // --- Attachments (FR-02) ---
    @OneToMany(mappedBy = "ticket", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<TicketAttachment> attachments = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public Ticket() {}

    public Ticket(
            String ticketNumber,
            String title,
            String description,
            TicketType submissionType,
            User requester,
            String requesterEmpId,
            String requesterName,
            String requesterEmail,
            String requesterDepartment,
            String requesterLocation,
            String requesterManager) {
        this(ticketNumber, title, description, submissionType, requester, requesterEmpId,
                requesterName, requesterEmail, requesterDepartment, requesterLocation,
                requesterManager, requester != null ? requester.getContactPhone() : null);
    }

    public Ticket(
            String ticketNumber,
            String title,
            String description,
            TicketType submissionType,
            User requester,
            String requesterEmpId,
            String requesterName,
            String requesterEmail,
            String requesterDepartment,
            String requesterLocation,
            String requesterManager,
            String requesterPhone) {
        this.ticketNumber = ticketNumber;
        this.title = title;
        this.description = description;
        this.submissionType = submissionType != null ? submissionType : TicketType.BUG;
        this.status = TicketStatus.SUBMITTED;
        this.requester = requester;
        this.requesterEmpId = requesterEmpId;
        this.requesterName = requesterName;
        this.requesterEmail = requesterEmail;
        this.requesterDepartment = requesterDepartment;
        this.requesterLocation = requesterLocation;
        this.requesterManager = requesterManager;
        this.requesterPhone = requesterPhone;
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

    public void addAttachment(TicketAttachment attachment) {
        attachments.add(attachment);
        attachment.setTicket(this);
    }

    public void removeAttachment(TicketAttachment attachment) {
        attachments.remove(attachment);
        attachment.setTicket(null);
    }

    // Getters and Setters
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getTicketNumber() { return ticketNumber; }
    public void setTicketNumber(String ticketNumber) { this.ticketNumber = ticketNumber; }

    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public TicketType getSubmissionType() { return submissionType; }
    public void setSubmissionType(TicketType submissionType) { this.submissionType = submissionType; }

    public TicketStatus getStatus() { return status; }
    public void setStatus(TicketStatus status) { this.status = status; }

    public TicketPriority getPriority() { return priority; }
    public void setPriority(TicketPriority priority) { this.priority = priority; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public String getAffectedService() { return affectedService; }
    public void setAffectedService(String affectedService) { this.affectedService = affectedService; }

    public User getRequester() { return requester; }
    public void setRequester(User requester) { this.requester = requester; }

    public String getRequesterEmpId() { return requesterEmpId; }
    public void setRequesterEmpId(String requesterEmpId) { this.requesterEmpId = requesterEmpId; }

    public String getRequesterName() { return requesterName; }
    public void setRequesterName(String requesterName) { this.requesterName = requesterName; }

    public String getRequesterEmail() { return requesterEmail; }
    public void setRequesterEmail(String requesterEmail) { this.requesterEmail = requesterEmail; }

    public String getRequesterDepartment() { return requesterDepartment; }
    public void setRequesterDepartment(String requesterDepartment) { this.requesterDepartment = requesterDepartment; }

    public String getRequesterLocation() { return requesterLocation; }
    public void setRequesterLocation(String requesterLocation) { this.requesterLocation = requesterLocation; }

    public String getRequesterManager() { return requesterManager; }
    public void setRequesterManager(String requesterManager) { this.requesterManager = requesterManager; }

    public String getRequesterPhone() { return requesterPhone; }
    public void setRequesterPhone(String requesterPhone) { this.requesterPhone = requesterPhone; }

    public Long getDepartmentId() { return departmentId; }
    public void setDepartmentId(Long departmentId) { this.departmentId = departmentId; }

    public String getAssignedTeam() { return assignedTeam; }
    public void setAssignedTeam(String assignedTeam) { this.assignedTeam = assignedTeam; }

    public User getAssignedUser() { return assignedUser; }
    public void setAssignedUser(User assignedUser) { this.assignedUser = assignedUser; }

    public String getAssignedUserName() { return assignedUserName; }
    public void setAssignedUserName(String assignedUserName) { this.assignedUserName = assignedUserName; }

    public Instant getAssignedAt() { return assignedAt; }
    public void setAssignedAt(Instant assignedAt) { this.assignedAt = assignedAt; }

    public Long getSlaPolicyId() { return slaPolicyId; }
    public void setSlaPolicyId(Long slaPolicyId) { this.slaPolicyId = slaPolicyId; }

    public Instant getResponseDeadline() { return responseDeadline; }
    public void setResponseDeadline(Instant responseDeadline) { this.responseDeadline = responseDeadline; }

    public Instant getResolutionDeadline() { return resolutionDeadline; }
    public void setResolutionDeadline(Instant resolutionDeadline) { this.resolutionDeadline = resolutionDeadline; }

    public Instant getFirstRespondedAt() { return firstRespondedAt; }
    public void setFirstRespondedAt(Instant firstRespondedAt) { this.firstRespondedAt = firstRespondedAt; }

    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }

    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }

    public boolean isSlaAtRisk() { return slaAtRisk; }
    public void setSlaAtRisk(boolean slaAtRisk) { this.slaAtRisk = slaAtRisk; }

    public boolean isSlaBreached() { return slaBreached; }
    public void setSlaBreached(boolean slaBreached) { this.slaBreached = slaBreached; }

    public long getSlaPausedTotalSeconds() { return slaPausedTotalSeconds; }
    public void setSlaPausedTotalSeconds(long slaPausedTotalSeconds) { this.slaPausedTotalSeconds = slaPausedTotalSeconds; }

    public Instant getSlaLastPausedAt() { return slaLastPausedAt; }
    public void setSlaLastPausedAt(Instant slaLastPausedAt) { this.slaLastPausedAt = slaLastPausedAt; }

    public Instant getPendingRequesterSince() { return pendingRequesterSince; }
    public void setPendingRequesterSince(Instant pendingRequesterSince) { this.pendingRequesterSince = pendingRequesterSince; }

    public String getResolutionSummary() { return resolutionSummary; }
    public void setResolutionSummary(String resolutionSummary) { this.resolutionSummary = resolutionSummary; }

    public String getRootCauseCategory() { return rootCauseCategory; }
    public void setRootCauseCategory(String rootCauseCategory) { this.rootCauseCategory = rootCauseCategory; }

    public User getResolver() { return resolver; }
    public void setResolver(User resolver) { this.resolver = resolver; }

    public Instant getReopenEligibleUntil() { return reopenEligibleUntil; }
    public void setReopenEligibleUntil(Instant reopenEligibleUntil) { this.reopenEligibleUntil = reopenEligibleUntil; }

    public Instant getAutoClosureDeadline() { return autoClosureDeadline; }
    public void setAutoClosureDeadline(Instant autoClosureDeadline) { this.autoClosureDeadline = autoClosureDeadline; }

    public String getCancellationReason() { return cancellationReason; }
    public void setCancellationReason(String cancellationReason) { this.cancellationReason = cancellationReason; }

    public String getDuplicateOfTicketNumber() { return duplicateOfTicketNumber; }
    public void setDuplicateOfTicketNumber(String duplicateOfTicketNumber) { this.duplicateOfTicketNumber = duplicateOfTicketNumber; }

    public List<TicketAttachment> getAttachments() { return attachments; }
    public void setAttachments(List<TicketAttachment> attachments) { this.attachments = attachments; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
