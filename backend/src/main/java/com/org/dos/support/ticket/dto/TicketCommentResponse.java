package com.org.dos.support.ticket.dto;

import com.org.dos.support.ticket.model.TicketComment;

import java.time.Instant;

/**
 * Response DTO for ticket comments.
 * Traceability: FR-21, FR-36, §3.1
 */
public record TicketCommentResponse(
        Long id,
        Long ticketId,
        Long authorId,
        String authorName,
        String authorUsername,
        String commentText,
        boolean isInternal,
        Instant createdAt
) {
    public static TicketCommentResponse fromEntity(TicketComment comment) {
        return new TicketCommentResponse(
                comment.getId(),
                comment.getTicket() != null ? comment.getTicket().getId() : null,
                comment.getAuthor() != null ? comment.getAuthor().getId() : null,
                comment.getAuthor() != null ? comment.getAuthor().getFullName() : "System",
                comment.getAuthor() != null ? comment.getAuthor().getUsername() : "system",
                comment.getCommentText(),
                comment.isInternal(),
                comment.getCreatedAt()
        );
    }
}
