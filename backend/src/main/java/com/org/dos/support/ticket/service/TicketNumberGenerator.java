package com.org.dos.support.ticket.service;

import com.org.dos.support.ticket.repository.TicketRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Service to generate unique, immutable, sequential ticket identifiers.
 * Format: DOS-YYYYMMDD-XXXX (e.g., DOS-20261019-0001)
 * Traceability: FR-04
 */
@Service
public class TicketNumberGenerator {

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");
    private final TicketRepository ticketRepository;
    private final AtomicLong dailyCounter = new AtomicLong(0);
    private String lastDateStr = "";

    public TicketNumberGenerator(TicketRepository ticketRepository) {
        this.ticketRepository = ticketRepository;
    }

    public synchronized String generateTicketNumber() {
        String todayStr = LocalDate.now().format(DATE_FORMATTER);
        String prefix = "DOS-" + todayStr + "-";

        if (!todayStr.equals(lastDateStr)) {
            lastDateStr = todayStr;
            long count = ticketRepository.countByTicketNumberPrefix(prefix);
            dailyCounter.set(count);
        }

        long nextVal = dailyCounter.incrementAndGet();
        String candidate = String.format("%s%04d", prefix, nextVal);

        // Collision safety fallback in case of race or restart
        while (ticketRepository.existsByTicketNumber(candidate)) {
            nextVal = dailyCounter.incrementAndGet();
            candidate = String.format("%s%04d", prefix, nextVal);
        }

        return candidate;
    }
}
