package com.org.dos.support.ticket.dto;

import com.org.dos.support.ticket.model.TicketType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for creating a new support ticket or defect.
 * Requester attributes are NOT supplied in this body; they are auto-populated from
 * the authenticated user session to preserve security and immutability (FR-03).
 * Traceability: FR-01, FR-03, FR-27
 */
@Schema(description = "Payload for submitting a new support request or bug defect")
public class TicketSubmitRequest {

    @NotBlank(message = "Title is required")
    @Size(max = 255, message = "Title cannot exceed 255 characters")
    @Schema(description = "Short, descriptive summary of the request or bug", example = "VPN disconnected during client meeting")
    private String title;

    @NotBlank(message = "Description is required")
    @Size(max = 10000, message = "Description cannot exceed 10,000 characters")
    @Schema(description = "Comprehensive details, error logs, or reproduction steps", example = "The GlobalProtect client threw error 503 when reconnecting.")
    private String description;

    @Schema(description = "Category of submission: BUG, SERVICE_REQUEST, or INCIDENT", example = "BUG")
    private TicketType submissionType = TicketType.BUG;

    @Size(max = 100, message = "Category cannot exceed 100 characters")
    @Schema(description = "Optional pre-selected business category", example = "Network & Infrastructure")
    private String category;

    @Size(max = 100, message = "Affected service cannot exceed 100 characters")
    @Schema(description = "Optional affected application, service, or tool", example = "GlobalProtect VPN")
    private String affectedService;

    public TicketSubmitRequest() {}

    public TicketSubmitRequest(String title, String description, TicketType submissionType, String category, String affectedService) {
        this.title = title;
        this.description = description;
        this.submissionType = submissionType != null ? submissionType : TicketType.BUG;
        this.category = category;
        this.affectedService = affectedService;
    }

    // Getters and Setters
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public TicketType getSubmissionType() { return submissionType; }
    public void setSubmissionType(TicketType submissionType) { this.submissionType = submissionType; }

    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }

    public String getAffectedService() { return affectedService; }
    public void setAffectedService(String affectedService) { this.affectedService = affectedService; }
}
