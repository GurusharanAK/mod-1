package com.org.dos.support.admin.model;

import com.org.dos.support.triage.model.Department;
import jakarta.persistence.*;

/**
 * Dynamic department routing rule entity mapped to {@code routing_rules}.
 * Traceability: FR-07, FR-38, §3.2, §3.5
 */
@Entity
@Table(name = "routing_rules")
public class RoutingRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_name", nullable = false, length = 100)
    private String ruleName;

    @Column(name = "category_pattern", nullable = false, length = 100)
    private String categoryPattern;

    @Column(name = "keyword_pattern", length = 255)
    private String keywordPattern;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "target_department_id", nullable = false)
    private Department targetDepartment;

    @Column(name = "priority_order", nullable = false)
    private int priorityOrder = 0;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    public RoutingRule() {}

    public RoutingRule(String ruleName, String categoryPattern, String keywordPattern,
                       Department targetDepartment, int priorityOrder, boolean active) {
        this.ruleName = ruleName;
        this.categoryPattern = categoryPattern;
        this.keywordPattern = keywordPattern;
        this.targetDepartment = targetDepartment;
        this.priorityOrder = priorityOrder;
        this.active = active;
    }

    public Long getId() { return id; }
    public String getRuleName() { return ruleName; }
    public void setRuleName(String ruleName) { this.ruleName = ruleName; }
    public String getCategoryPattern() { return categoryPattern; }
    public void setCategoryPattern(String categoryPattern) { this.categoryPattern = categoryPattern; }
    public String getKeywordPattern() { return keywordPattern; }
    public void setKeywordPattern(String keywordPattern) { this.keywordPattern = keywordPattern; }
    public Department getTargetDepartment() { return targetDepartment; }
    public void setTargetDepartment(Department targetDepartment) { this.targetDepartment = targetDepartment; }
    public int getPriorityOrder() { return priorityOrder; }
    public void setPriorityOrder(int priorityOrder) { this.priorityOrder = priorityOrder; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
}
