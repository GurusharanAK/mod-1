package com.org.dos.support.sla.calculator;

import com.org.dos.support.sla.model.BusinessCalendar;
import com.org.dos.support.sla.model.CalendarHoliday;
import org.springframework.stereotype.Component;

import java.time.*;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * High-precision business calendar deadline and elapsed-time calculator.
 * Excludes non-working hours, weekends, and calendar holidays when is24x7 is false,
 * with explicit loop bounds and work-window validation.
 * Traceability: FR-14, FR-20, OQ-02, OQ-15, P1 §3.3
 */
@Component
public class SlaDeadlineCalculator {

    private static final int MAX_CALENDAR_DAYS = 3650;

    public Instant calculateDeadline(
            Instant startInstant,
            int targetMinutes,
            BusinessCalendar calendar,
            List<CalendarHoliday> holidays,
            boolean is24x7) {

        if (startInstant == null || targetMinutes <= 0) {
            return startInstant;
        }
        if (is24x7) {
            return startInstant.plus(Duration.ofMinutes(targetMinutes));
        }

        CalendarContext ctx = buildContext(calendar, holidays);
        ZonedDateTime current = startInstant.atZone(ctx.zoneId());
        long remainingMinutes = targetMinutes;
        int iterations = 0;

        while (remainingMinutes > 0) {
            if (++iterations > MAX_CALENDAR_DAYS) {
                throw new IllegalStateException("Exceeded maximum calendar lookahead days (" + MAX_CALENDAR_DAYS + ")");
            }
            LocalDate currentDate = current.toLocalDate();
            LocalTime currentTime = current.toLocalTime();

            if (!ctx.workDays().contains(current.getDayOfWeek()) || ctx.holidayDates().contains(currentDate)) {
                current = current.plusDays(1).with(ctx.workStart());
                continue;
            }
            if (currentTime.isBefore(ctx.workStart())) {
                current = current.with(ctx.workStart());
                currentTime = ctx.workStart();
            }
            if (!currentTime.isBefore(ctx.workEnd())) {
                current = current.plusDays(1).with(ctx.workStart());
                continue;
            }

            long availableMinutesToday = Duration.between(currentTime, ctx.workEnd()).toMinutes();
            if (remainingMinutes <= availableMinutesToday) {
                current = current.plusMinutes(remainingMinutes);
                remainingMinutes = 0;
            } else {
                remainingMinutes -= availableMinutesToday;
                current = current.plusDays(1).with(ctx.workStart());
            }
        }
        return current.toInstant();
    }

    /**
     * Computes actual working minutes elapsed between {@code start} and {@code end}.
     */
    public long calculateBusinessMinutesElapsed(
            Instant start,
            Instant end,
            BusinessCalendar calendar,
            List<CalendarHoliday> holidays,
            boolean is24x7) {
        if (start == null || end == null || !end.isAfter(start)) {
            return 0L;
        }
        if (is24x7) {
            return Duration.between(start, end).toMinutes();
        }

        CalendarContext ctx = buildContext(calendar, holidays);
        ZonedDateTime cursor = start.atZone(ctx.zoneId());
        ZonedDateTime endZoned = end.atZone(ctx.zoneId());
        long totalMinutes = 0L;
        int iterations = 0;

        while (cursor.isBefore(endZoned)) {
            if (++iterations > MAX_CALENDAR_DAYS) {
                throw new IllegalStateException("Exceeded maximum calendar lookahead days (" + MAX_CALENDAR_DAYS + ")");
            }
            LocalDate date = cursor.toLocalDate();
            if (!ctx.workDays().contains(cursor.getDayOfWeek()) || ctx.holidayDates().contains(date)) {
                cursor = cursor.plusDays(1).with(ctx.workStart());
                continue;
            }
            ZonedDateTime windowStart = date.atTime(ctx.workStart()).atZone(ctx.zoneId());
            ZonedDateTime windowEnd = date.atTime(ctx.workEnd()).atZone(ctx.zoneId());

            if (cursor.isBefore(windowStart)) {
                cursor = windowStart;
            }
            if (!cursor.isBefore(windowEnd)) {
                cursor = cursor.plusDays(1).with(ctx.workStart());
                continue;
            }
            ZonedDateTime sliceEnd = endZoned.isBefore(windowEnd) ? endZoned : windowEnd;
            if (sliceEnd.isAfter(cursor)) {
                totalMinutes += Duration.between(cursor, sliceEnd).toMinutes();
            }
            cursor = cursor.plusDays(1).with(ctx.workStart());
        }
        return totalMinutes;
    }

    /**
     * Advances forward by a whole number of business days respecting holidays & work days (FR-20).
     */
    public Instant addBusinessDays(
            Instant startInstant,
            int businessDays,
            BusinessCalendar calendar,
            List<CalendarHoliday> holidays) {
        if (startInstant == null || businessDays <= 0) {
            return startInstant;
        }
        CalendarContext ctx = buildContext(calendar, holidays);
        ZonedDateTime current = startInstant.atZone(ctx.zoneId());
        int counted = 0;
        int iterations = 0;

        while (counted < businessDays) {
            if (++iterations > MAX_CALENDAR_DAYS) {
                throw new IllegalStateException("Exceeded maximum calendar lookahead days (" + MAX_CALENDAR_DAYS + ")");
            }
            current = current.plusDays(1);
            if (ctx.workDays().contains(current.getDayOfWeek())
                    && !ctx.holidayDates().contains(current.toLocalDate())) {
                counted++;
            }
        }
        return current.toInstant();
    }

    private CalendarContext buildContext(BusinessCalendar calendar, List<CalendarHoliday> holidays) {
        ZoneId zoneId;
        try {
            zoneId = ZoneId.of(calendar != null && calendar.getTimezone() != null ? calendar.getTimezone() : "UTC");
        } catch (Exception e) {
            zoneId = ZoneOffset.UTC;
        }
        LocalTime workStart = calendar != null && calendar.getWorkStartTime() != null
                ? calendar.getWorkStartTime() : LocalTime.of(9, 0);
        LocalTime workEnd = calendar != null && calendar.getWorkEndTime() != null
                ? calendar.getWorkEndTime() : LocalTime.of(18, 0);

        if (!workStart.isBefore(workEnd)) {
            throw new IllegalArgumentException("Business calendar workStartTime must precede workEndTime");
        }

        Set<DayOfWeek> workDays = parseWorkDays(calendar != null ? calendar.getWorkDays() : null);
        Set<LocalDate> holidayDates = (holidays != null)
                ? holidays.stream().map(CalendarHoliday::getHolidayDate).collect(Collectors.toSet())
                : Set.of();

        return new CalendarContext(zoneId, workStart, workEnd, workDays, holidayDates);
    }

    private Set<DayOfWeek> parseWorkDays(String workDaysStr) {
        if (workDaysStr == null || workDaysStr.isBlank()) {
            return Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);
        }
        return Arrays.stream(workDaysStr.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(String::toUpperCase)
                .map(DayOfWeek::valueOf)
                .collect(Collectors.toSet());
    }

    private record CalendarContext(
            ZoneId zoneId,
            LocalTime workStart,
            LocalTime workEnd,
            Set<DayOfWeek> workDays,
            Set<LocalDate> holidayDates
    ) {}
}
