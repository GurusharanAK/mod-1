package com.org.dos.support.triage.model;

import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Entity persisting AI triage classification, confidence, rationale, and metadata.
 * Traceability: FR-05, FR-06, FR-07, FR-08, FR-09, FR-29
 */
@Entity
@Table(name = "ticket_ai_triage")
public class TicketAiTriage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false, unique = true)
    private Ticket ticket;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "recommended_type", nullable = false, length = 50)
    private TicketType recommendedType;

    @Column(name = "recommended_category", nullable = false, length = 100)
    private String recommendedCategory;

    @Column(name = "recommended_affected_service", length = 100)
    private String recommendedAffectedService;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "recommended_department_id", nullable = false)
    private Department recommendedDepartment;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "recommended_priority", nullable = false, length = 10)
    private TicketPriority recommendedPriority;

    @Column(name = "confidence_score", nullable = false, precision = 5, scale = 4)
    private BigDecimal confidenceScore;

    @Column(name = "rationale", nullable = false, columnDefinition = "TEXT")
    private String rationale;

    @Column(name = "extracted_symptoms", columnDefinition = "TEXT")
    private String extractedSymptoms;

    @Column(name = "urgency_indicators", columnDefinition = "TEXT")
    private String urgencyIndicators;

    @Column(name = "keywords", columnDefinition = "TEXT")
    private String keywords;

    @Column(name = "model_version", nullable = false, length = 100)
    private String modelVersion;

    @Column(name = "prompt_version", nullable = false, length = 50)
    private String promptVersion;

    @Column(name = "raw_response_json", columnDefinition = "TEXT")
    private String rawResponseJson;

    @Column(name = "is_auto_applied", nullable = false)
    private boolean isAutoApplied = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    public TicketAiTriage() {}

    public TicketAiTriage(
            Ticket ticket,
            TicketType recommendedType,
            String recommendedCategory,
            Department recommendedDepartment,
            TicketPriority recommendedPriority,
            BigDecimal confidenceScore,
            String rationale,
            String extractedSymptoms,
            String urgencyIndicators,
            String keywords,
            String modelVersion,
            String promptVersion,
            String rawResponseJson,
            boolean isAutoApplied) {
        this(ticket, recommendedType, recommendedCategory, null, recommendedDepartment,
                recommendedPriority, confidenceScore, rationale, extractedSymptoms,
                urgencyIndicators, keywords, modelVersion, promptVersion, rawResponseJson, isAutoApplied);
    }

    public TicketAiTriage(
            Ticket ticket,
            TicketType recommendedType,
            String recommendedCategory,
            String recommendedAffectedService,
            Department recommendedDepartment,
            TicketPriority recommendedPriority,
            BigDecimal confidenceScore,
            String rationale,
            String extractedSymptoms,
            String urgencyIndicators,
            String keywords,
            String modelVersion,
            String promptVersion,
            String rawResponseJson,
            boolean isAutoApplied) {
        this.ticket = ticket;
        this.recommendedType = recommendedType;
        this.recommendedCategory = recommendedCategory;
        this.recommendedAffectedService = recommendedAffectedService;
        this.recommendedDepartment = recommendedDepartment;
        this.recommendedPriority = recommendedPriority;
        this.confidenceScore = confidenceScore;
        this.rationale = rationale;
        this.extractedSymptoms = extractedSymptoms;
        this.urgencyIndicators = urgencyIndicators;
        this.keywords = keywords;
        this.modelVersion = modelVersion;
        this.promptVersion = promptVersion;
        this.rawResponseJson = rawResponseJson;
        this.isAutoApplied = isAutoApplied;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Ticket getTicket() { return ticket; }
    public void setTicket(Ticket ticket) { this.ticket = ticket; }

    public TicketType getRecommendedType() { return recommendedType; }
    public void setRecommendedType(TicketType recommendedType) { this.recommendedType = recommendedType; }

    public String getRecommendedCategory() { return recommendedCategory; }
    public void setRecommendedCategory(String recommendedCategory) { this.recommendedCategory = recommendedCategory; }

    public String getRecommendedAffectedService() { return recommendedAffectedService; }
    public void setRecommendedAffectedService(String recommendedAffectedService) { this.recommendedAffectedService = recommendedAffectedService; }

    public Department getRecommendedDepartment() { return recommendedDepartment; }
    public void setRecommendedDepartment(Department recommendedDepartment) { this.recommendedDepartment = recommendedDepartment; }

    public TicketPriority getRecommendedPriority() { return recommendedPriority; }
    public void setRecommendedPriority(TicketPriority recommendedPriority) { this.recommendedPriority = recommendedPriority; }

    public BigDecimal getConfidenceScore() { return confidenceScore; }
    public void setConfidenceScore(BigDecimal confidenceScore) { this.confidenceScore = confidenceScore; }

    public String getRationale() { return rationale; }
    public void setRationale(String rationale) { this.rationale = rationale; }

    public String getExtractedSymptoms() { return extractedSymptoms; }
    public void setExtractedSymptoms(String extractedSymptoms) { this.extractedSymptoms = extractedSymptoms; }

    public String getUrgencyIndicators() { return urgencyIndicators; }
    public void setUrgencyIndicators(String urgencyIndicators) { this.urgencyIndicators = urgencyIndicators; }

    public String getKeywords() { return keywords; }
    public void setKeywords(String keywords) { this.keywords = keywords; }

    public String getModelVersion() { return modelVersion; }
    public void setModelVersion(String modelVersion) { this.modelVersion = modelVersion; }

    public String getPromptVersion() { return promptVersion; }
    public void setPromptVersion(String promptVersion) { this.promptVersion = promptVersion; }

    public String getRawResponseJson() { return rawResponseJson; }
    public void setRawResponseJson(String rawResponseJson) { this.rawResponseJson = rawResponseJson; }

    public boolean isAutoApplied() { return isAutoApplied; }
    public void setAutoApplied(boolean autoApplied) { isAutoApplied = autoApplied; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
