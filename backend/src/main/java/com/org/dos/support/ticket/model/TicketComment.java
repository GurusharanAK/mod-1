package com.org.dos.support.ticket.model;

import com.org.dos.support.auth.model.User;
import jakarta.persistence.*;
import java.time.Instant;

/**
 * Persistent comment entity mapped to {@code ticket_comments}.
 * Traceability: FR-18, §3.1 Schema Parity
 */
@Entity
@Table(name = "ticket_comments")
public class TicketComment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "ticket_id", nullable = false)
    private Ticket ticket;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "author_id", nullable = false)
    private User author;

    @Column(name = "comment_text", nullable = false, columnDefinition = "TEXT")
    private String commentText;

    @Column(name = "is_internal", nullable = false)
    private boolean internal = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public TicketComment() {
    }

    public TicketComment(Ticket ticket, User author, String commentText, boolean internal) {
        this.ticket = ticket;
        this.author = author;
        this.commentText = commentText;
        this.internal = internal;
    }

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public Long getId() { return id; }
    public Ticket getTicket() { return ticket; }
    public User getAuthor() { return author; }
    public String getCommentText() { return commentText; }
    public boolean isInternal() { return internal; }
    public Instant getCreatedAt() { return createdAt; }

    public void setTicket(Ticket ticket) { this.ticket = ticket; }
    public void setAuthor(User author) { this.author = author; }
    public void setCommentText(String commentText) { this.commentText = commentText; }
    public void setInternal(boolean internal) { this.internal = internal; }
}
