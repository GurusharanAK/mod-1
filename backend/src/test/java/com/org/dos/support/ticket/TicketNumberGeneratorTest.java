package com.org.dos.support.ticket;

import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.service.TicketNumberGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Unit tests for TicketNumberGenerator verifying format and sequence incrementation.
 * Traceability: FR-04
 */
@ExtendWith(MockitoExtension.class)
class TicketNumberGeneratorTest {

    @Mock
    private TicketRepository ticketRepository;

    @Test
    @DisplayName("FR-04: Ticket number adheres to DOS-YYYYMMDD-XXXX format and increments sequentially")
    void shouldGenerateFormattedTicketNumbers() {
        when(ticketRepository.countByTicketNumberPrefix(anyString())).thenReturn(0L);
        when(ticketRepository.existsByTicketNumber(anyString())).thenReturn(false);

        TicketNumberGenerator generator = new TicketNumberGenerator(ticketRepository);

        String id1 = generator.generateTicketNumber();
        String id2 = generator.generateTicketNumber();

        String expectedDate = LocalDate.now(java.time.ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        String expectedPrefix = "DOS-" + expectedDate + "-";

        assertTrue(id1.startsWith(expectedPrefix));
        assertTrue(id2.startsWith(expectedPrefix));

        assertEquals(expectedPrefix + "0001", id1);
        assertEquals(expectedPrefix + "0002", id2);
    }
}
