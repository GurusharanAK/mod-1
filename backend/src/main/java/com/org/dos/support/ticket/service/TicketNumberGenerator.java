package com.org.dos.support.ticket.service;

import com.org.dos.support.ticket.model.TicketNumberSequence;
import com.org.dos.support.ticket.repository.TicketNumberSequenceRepository;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Generates unique sequential ticket identifiers in format DOS-YYYYMMDD-XXXX
 * using a DB-backed pessimistic sequence per UTC date (safe across replicas).
 * Traceability: FR-04, §3.3
 */
@Service
public class TicketNumberGenerator {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final TicketRepository ticketRepository;
    private final TicketNumberSequenceRepository sequenceRepository;
    private final PlatformTransactionManager transactionManager;

    // In-memory counter fallback when constructed in 1-arg unit tests without JPA repository
    private String fallbackDate = "";
    private final AtomicLong fallbackCounter = new AtomicLong(0);

    public TicketNumberGenerator(TicketRepository ticketRepository) {
        this(ticketRepository, null, null);
    }

    public TicketNumberGenerator(
            TicketRepository ticketRepository,
            TicketNumberSequenceRepository sequenceRepository) {
        this(ticketRepository, sequenceRepository, null);
    }

    @Autowired
    public TicketNumberGenerator(
            TicketRepository ticketRepository,
            TicketNumberSequenceRepository sequenceRepository,
            @Autowired(required = false) PlatformTransactionManager transactionManager) {
        this.ticketRepository = ticketRepository;
        this.sequenceRepository = sequenceRepository;
        this.transactionManager = transactionManager;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public String generateTicketNumber() {
        String dateStr = LocalDate.now(ZoneOffset.UTC).format(DATE_FORMATTER);
        String prefix = "DOS-" + dateStr + "-";

        if (sequenceRepository == null) {
            return generateWithFallbackCounter(dateStr, prefix);
        }

        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                String allocated = allocateSequenceInNewTx(dateStr, prefix);
                if (allocated != null) {
                    return allocated;
                }
            } catch (DataIntegrityViolationException concurrentInsert) {
                // First-of-day insert race is isolated in PROPAGATION_REQUIRES_NEW so caller TX stays clean.
            }
        }

        throw new IllegalStateException("Failed to allocate ticket number for date " + dateStr);
    }

    private String allocateSequenceInNewTx(String dateStr, String prefix) {
        if (transactionManager != null) {
            TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
            txTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            return txTemplate.execute(status -> allocateNextCandidate(dateStr, prefix));
        }
        return allocateNextCandidate(dateStr, prefix);
    }

    private String allocateNextCandidate(String dateStr, String prefix) {
        TicketNumberSequence seq = sequenceRepository.findForUpdateBySeqDate(dateStr).orElse(null);
        if (seq == null) {
            long existingCount = ticketRepository.countByTicketNumberPrefix(prefix);
            seq = sequenceRepository.saveAndFlush(new TicketNumberSequence(dateStr, existingCount));
            seq = sequenceRepository.findForUpdateBySeqDate(dateStr).orElse(seq);
        }

        String candidate;
        do {
            long nextVal = seq.nextSequence();
            candidate = String.format("%s%04d", prefix, nextVal);
        } while (ticketRepository.existsByTicketNumber(candidate));

        sequenceRepository.save(seq);
        return candidate;
    }

    private synchronized String generateWithFallbackCounter(String dateStr, String prefix) {
        if (!dateStr.equals(fallbackDate)) {
            fallbackDate = dateStr;
            fallbackCounter.set(ticketRepository.countByTicketNumberPrefix(prefix));
        }
        String candidate;
        do {
            long seq = fallbackCounter.incrementAndGet();
            candidate = String.format("%s%04d", prefix, seq);
        } while (ticketRepository.existsByTicketNumber(candidate));
        return candidate;
    }
}
