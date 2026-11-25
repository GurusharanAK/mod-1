package com.org.dos.support.sla.model;

import com.org.dos.support.ticket.model.TicketType;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * SLA Policy configuration defining service-level commitments across priorities.
 * Traceability: FR-14, FR-15, FR-16, FR-38
 */
@Entity
@Table(name = "sla_policies")
public class SlaPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "policy_name", nullable = false, unique = true, length = 100)
    private String policyName;

    @Column(name = "description", length = 255)
    private String description;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "calendar_id", nullable = false)
    private BusinessCalendar calendar;

    @Column(name = "is_default", nullable = false)
    private boolean isDefault = false;

    @Column(name = "is_active", nullable = false)
    private boolean isActive = true;

    @Column(name = "department_id")
    private Long departmentId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "submission_type", length = 50)
    private TicketType submissionType;

    @Column(name = "priority_order", nullable = false)
    private int priorityOrder = 0;

    @OneToMany(mappedBy = "policy", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    private List<SlaPolicyTarget> targets = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public SlaPolicy() {}

    public SlaPolicy(String policyName, String description, BusinessCalendar calendar, boolean isDefault) {
        this.policyName = policyName;
        this.description = description;
        this.calendar = calendar;
        this.isDefault = isDefault;
        this.isActive = true;
        this.createdAt = Instant.now();
    }

    public void addTarget(SlaPolicyTarget target) {
        targets.add(target);
        target.setPolicy(this);
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getPolicyName() { return policyName; }
    public void setPolicyName(String policyName) { this.policyName = policyName; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public BusinessCalendar getCalendar() { return calendar; }
    public void setCalendar(BusinessCalendar calendar) { this.calendar = calendar; }

    public boolean isDefault() { return isDefault; }
    public void setDefault(boolean aDefault) { isDefault = aDefault; }

    public boolean isActive() { return isActive; }
    public void setActive(boolean active) { isActive = active; }

    public List<SlaPolicyTarget> getTargets() { return targets; }
    public void setTargets(List<SlaPolicyTarget> targets) { this.targets = targets; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Long getDepartmentId() { return departmentId; }
    public void setDepartmentId(Long departmentId) { this.departmentId = departmentId; }

    public TicketType getSubmissionType() { return submissionType; }
    public void setSubmissionType(TicketType submissionType) { this.submissionType = submissionType; }

    public int getPriorityOrder() { return priorityOrder; }
    public void setPriorityOrder(int priorityOrder) { this.priorityOrder = priorityOrder; }
}
