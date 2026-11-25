package com.org.dos.support.ticket.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for posting a ticket comment or internal resolver note.
 * Traceability: FR-21, FR-36, §3.1
 */
public record TicketCommentRequest(
        @NotBlank(message = "Comment text is required")
        @Size(max = 5000, message = "Comment cannot exceed 5000 characters")
        String commentText,

        boolean isInternal
) {
}
