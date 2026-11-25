package com.org.dos.support.ticket.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Atomic per-UTC-day sequence counter for DOS-YYYYMMDD-XXXX ticket numbers.
 * Traceability: FR-04, §3.3
 */
@Entity
@Table(name = "ticket_number_sequences")
public class TicketNumberSequence {

    @Id
    @Column(name = "seq_date", nullable = false, length = 8)
    private String seqDate;

    @Column(name = "last_seq", nullable = false)
    private long lastSeq;

    public TicketNumberSequence() {
    }

    public TicketNumberSequence(String seqDate, long lastSeq) {
        this.seqDate = seqDate;
        this.lastSeq = lastSeq;
    }

    public String getSeqDate() {
        return seqDate;
    }

    public long getLastSeq() {
        return lastSeq;
    }

    public long nextSequence() {
        this.lastSeq += 1;
        return this.lastSeq;
    }
}
