package com.org.dos.support.sla.model;

import com.org.dos.support.ticket.model.TicketPriority;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Priority-specific response and resolution targets within an SLA Policy.
 * Traceability: FR-08, FR-14, FR-15, FR-16
 */
@Entity
@Table(name = "sla_policy_targets", uniqueConstraints = {
        @UniqueConstraint(name = "uk_policy_priority", columnNames = {"policy_id", "priority"})
})
public class SlaPolicyTarget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "policy_id", nullable = false)
    private SlaPolicy policy;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "priority", nullable = false, length = 10)
    private TicketPriority priority;

    @Column(name = "response_target_minutes", nullable = false)
    private int responseTargetMinutes;

    @Column(name = "resolution_target_minutes", nullable = false)
    private int resolutionTargetMinutes;

    @Column(name = "warning_threshold_pcts", nullable = false, length = 50)
    private String warningThresholdPcts = "50,75,90";

    @Column(name = "is_24x7", nullable = false)
    private boolean is24x7 = false;

    public SlaPolicyTarget() {}

    public SlaPolicyTarget(
            SlaPolicy policy,
            TicketPriority priority,
            int responseTargetMinutes,
            int resolutionTargetMinutes,
            String warningThresholdPcts,
            boolean is24x7) {
        this.policy = policy;
        this.priority = priority;
        this.responseTargetMinutes = responseTargetMinutes;
        this.resolutionTargetMinutes = resolutionTargetMinutes;
        this.warningThresholdPcts = warningThresholdPcts != null ? warningThresholdPcts : "50,75,90";
        this.is24x7 = is24x7;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public SlaPolicy getPolicy() { return policy; }
    public void setPolicy(SlaPolicy policy) { this.policy = policy; }

    public TicketPriority getPriority() { return priority; }
    public void setPriority(TicketPriority priority) { this.priority = priority; }

    public int getResponseTargetMinutes() { return responseTargetMinutes; }
    public void setResponseTargetMinutes(int responseTargetMinutes) { this.responseTargetMinutes = responseTargetMinutes; }

    public int getResolutionTargetMinutes() { return resolutionTargetMinutes; }
    public void setResolutionTargetMinutes(int resolutionTargetMinutes) { this.resolutionTargetMinutes = resolutionTargetMinutes; }

    public String getWarningThresholdPcts() { return warningThresholdPcts; }
    public void setWarningThresholdPcts(String warningThresholdPcts) { this.warningThresholdPcts = warningThresholdPcts; }

    public boolean is24x7() { return is24x7; }
    public void set24x7(boolean is24x7) { this.is24x7 = is24x7; }
}
