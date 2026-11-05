package com.org.dos.support.sla;

import com.org.dos.support.sla.calculator.SlaDeadlineCalculator;
import com.org.dos.support.sla.model.BusinessCalendar;
import com.org.dos.support.sla.model.CalendarHoliday;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.temporal.ChronoUnit;

/**
 * Unit tests for SlaDeadlineCalculator covering 24x7 and business-hour deadline computation.
 * Traceability: FR-14, OQ-02, OQ-15
 */
class SlaDeadlineCalculatorTest {

    private SlaDeadlineCalculator calculator;
    private BusinessCalendar stdCalendar;  // 09:00-18:00 UTC, Mon-Fri

    @BeforeEach
    void setUp() {
        calculator = new SlaDeadlineCalculator();
        stdCalendar = new BusinessCalendar(
                "Standard Business Calendar",
                "UTC",
                LocalTime.of(9, 0),
                LocalTime.of(18, 0),
                "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY",
                true
        );
    }

    @Test
    @DisplayName("FR-14: 24x7 deadline is simply start + targetMinutes, ignoring calendar")
    void should_compute_24x7_deadline_directly() {
        Instant start = ZonedDateTime.of(2026, 10, 20, 14, 0, 0, 0, ZoneOffset.UTC).toInstant();
        // Tuesday 14:00 UTC + 15 minutes = 14:15 UTC
        Instant result = calculator.calculateDeadline(start, 15, stdCalendar, List.of(), true);
        assertThat(result).isEqualTo(start.plus(15, ChronoUnit.MINUTES));
    }

    @Test
    @DisplayName("FR-14: Business hour deadline when start is mid-working-day, same day")
    void should_compute_same_day_deadline_within_working_hours() {
        // Wednesday 09:00 UTC + 60 min = 10:00 UTC
        Instant start = ZonedDateTime.of(2026, 10, 21, 9, 0, 0, 0, ZoneOffset.UTC).toInstant();
        Instant expected = ZonedDateTime.of(2026, 10, 21, 10, 0, 0, 0, ZoneOffset.UTC).toInstant();
        Instant result = calculator.calculateDeadline(start, 60, stdCalendar, List.of(), false);
        assertThat(result).isEqualTo(expected);
    }

    @Test
    @DisplayName("FR-14: Deadline rolls over to next business morning when end of day is reached")
    void should_roll_over_deadline_to_next_day_when_end_of_day_reached() {
        // Wednesday 17:30 UTC + 60 min:
        // 30 min available today → need 30 more min → next day 09:30 UTC
        Instant start = ZonedDateTime.of(2026, 10, 21, 17, 30, 0, 0, ZoneOffset.UTC).toInstant();
        Instant expected = ZonedDateTime.of(2026, 10, 22, 9, 30, 0, 0, ZoneOffset.UTC).toInstant();
        Instant result = calculator.calculateDeadline(start, 60, stdCalendar, List.of(), false);
        assertThat(result).isEqualTo(expected);
    }

    @Test
    @DisplayName("FR-14: Start before working hours is advanced to work start before counting")
    void should_advance_start_before_working_hours_to_work_start() {
        // Wednesday 07:00 UTC + 30 min → 09:30 UTC same day
        Instant start = ZonedDateTime.of(2026, 10, 21, 7, 0, 0, 0, ZoneOffset.UTC).toInstant();
        Instant expected = ZonedDateTime.of(2026, 10, 21, 9, 30, 0, 0, ZoneOffset.UTC).toInstant();
        Instant result = calculator.calculateDeadline(start, 30, stdCalendar, List.of(), false);
        assertThat(result).isEqualTo(expected);
    }

    @Test
    @DisplayName("FR-14: Weekend days (Sat, Sun) are skipped entirely when computing business deadline")
    void should_skip_weekend_days_when_computing_deadline() {
        // Friday 17:30 UTC + 60 min:
        // 30 min available Friday → skip Sat + Sun → continue Monday 09:00 → 30 more min = Monday 09:30 UTC
        Instant start = ZonedDateTime.of(2026, 10, 23, 17, 30, 0, 0, ZoneOffset.UTC).toInstant(); // Friday
        Instant expected = ZonedDateTime.of(2026, 10, 26, 9, 30, 0, 0, ZoneOffset.UTC).toInstant(); // Monday
        Instant result = calculator.calculateDeadline(start, 60, stdCalendar, List.of(), false);
        assertThat(result).isEqualTo(expected);
    }

    @Test
    @DisplayName("FR-14: Calendar holidays are skipped just like weekends")
    void should_skip_calendar_holidays_when_computing_deadline() {
        // Monday 17:30 UTC + 60 min. Tuesday is a holiday.
        // 30 min avail Mon → skip Tue (holiday) → Wed 09:00 → 30 more min = Wed 09:30 UTC
        LocalDate tuesday = LocalDate.of(2026, 10, 27);
        CalendarHoliday holiday = new CalendarHoliday();
        holiday.setHolidayDate(tuesday);
        holiday.setHolidayName("Test Holiday");

        Instant start = ZonedDateTime.of(2026, 10, 26, 17, 30, 0, 0, ZoneOffset.UTC).toInstant(); // Monday
        Instant expected = ZonedDateTime.of(2026, 10, 28, 9, 30, 0, 0, ZoneOffset.UTC).toInstant(); // Wednesday
        Instant result = calculator.calculateDeadline(start, 60, stdCalendar, List.of(holiday), false);
        assertThat(result).isEqualTo(expected);
    }

    @Test
    @DisplayName("FR-14: null startInstant returns null")
    void should_return_null_when_start_instant_is_null() {
        Instant result = calculator.calculateDeadline(null, 60, stdCalendar, List.of(), false);
        assertThat(result).isNull();
    }

    @Test
    @DisplayName("FR-14: zero targetMinutes returns startInstant unchanged")
    void should_return_start_when_target_minutes_is_zero() {
        Instant start = Instant.now();
        Instant result = calculator.calculateDeadline(start, 0, stdCalendar, List.of(), false);
        assertThat(result).isEqualTo(start);
    }

    @Test
    @DisplayName("FR-14: 24x7 P1 response deadline - 15 minutes regardless of time of day")
    void should_compute_p1_24x7_response_deadline_correctly() {
        // Sunday midnight + 15 min = Sunday 00:15 (24x7 doesn't care about business hours)
        Instant start = ZonedDateTime.of(2026, 10, 25, 0, 0, 0, 0, ZoneOffset.UTC).toInstant();
        Instant result = calculator.calculateDeadline(start, 15, stdCalendar, List.of(), true);
        assertThat(result).isEqualTo(start.plus(15, ChronoUnit.MINUTES));
    }

    @Test
    @DisplayName("FR-14: P4 resolution deadline (72h / 4320 min business hours) rolls over multiple days")
    void should_compute_p4_resolution_deadline_spanning_multiple_days() {
        // Monday 09:00 + 4320 biz-hour-minutes = 9 working days (each 9h = 540 min)
        // 4320 / 540 = 8 full days, rem = 0 min
        // Monday + 8 working days = Thursday (next week + 1) = 2026-11-05 (next next week Thursday? Let me count)
        // Mon 10/26, Tue 10/27, Wed 10/28, Thu 10/29, Fri 10/30, Mon 11/02, Tue 11/03, Wed 11/04 = 8 days
        // 8 full days * 540 = 4320 → deadline is end of Wed 11/04 18:00
        Instant start = ZonedDateTime.of(2026, 10, 26, 9, 0, 0, 0, ZoneOffset.UTC).toInstant(); // Monday
        Instant result = calculator.calculateDeadline(start, 4320, stdCalendar, List.of(), false);
        Instant expected = ZonedDateTime.of(2026, 11, 4, 18, 0, 0, 0, ZoneOffset.UTC).toInstant();
        assertThat(result).isEqualTo(expected);
    }
}
