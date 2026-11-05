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
 * High-precision business calendar deadline calculator.
 * Excludes non-working hours, weekends, and calendar holidays when is24x7 is false.
 * Traceability: FR-14, OQ-02, OQ-15
 */
@Component
public class SlaDeadlineCalculator {

    /**
     * Calculates the exact deadline Instant from a given start time and duration target in minutes.
     */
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

        ZoneId zoneId;
        try {
            zoneId = ZoneId.of(calendar != null && calendar.getTimezone() != null ? calendar.getTimezone() : "UTC");
        } catch (Exception e) {
            zoneId = ZoneOffset.UTC;
        }

        LocalTime workStart = calendar != null ? calendar.getWorkStartTime() : LocalTime.of(9, 0);
        LocalTime workEnd = calendar != null ? calendar.getWorkEndTime() : LocalTime.of(18, 0);

        Set<DayOfWeek> workDays = parseWorkDays(calendar != null ? calendar.getWorkDays() : null);
        Set<LocalDate> holidayDates = (holidays != null)
                ? holidays.stream().map(CalendarHoliday::getHolidayDate).collect(Collectors.toSet())
                : Set.of();

        ZonedDateTime current = startInstant.atZone(zoneId);
        long remainingMinutes = targetMinutes;

        while (remainingMinutes > 0) {
            LocalDate currentDate = current.toLocalDate();
            LocalTime currentTime = current.toLocalTime();

            // Check if today is a non-working day (weekend or holiday)
            if (!workDays.contains(current.getDayOfWeek()) || holidayDates.contains(currentDate)) {
                // Advance to start of next day
                current = current.plusDays(1).with(workStart);
                continue;
            }

            // Before working hours -> advance to work start
            if (currentTime.isBefore(workStart)) {
                current = current.with(workStart);
                currentTime = workStart;
            }

            // After working hours -> advance to start of next day
            if (!currentTime.isBefore(workEnd)) {
                current = current.plusDays(1).with(workStart);
                continue;
            }

            // Inside working window on a valid working day
            long availableMinutesToday = Duration.between(currentTime, workEnd).toMinutes();

            if (remainingMinutes <= availableMinutesToday) {
                current = current.plusMinutes(remainingMinutes);
                remainingMinutes = 0;
            } else {
                remainingMinutes -= availableMinutesToday;
                current = current.plusDays(1).with(workStart);
            }
        }

        return current.toInstant();
    }

    private Set<DayOfWeek> parseWorkDays(String workDaysStr) {
        if (workDaysStr == null || workDaysStr.isBlank()) {
            return Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);
        }
        return Arrays.stream(workDaysStr.split(","))
                .map(String::trim)
                .map(String::toUpperCase)
                .map(DayOfWeek::valueOf)
                .collect(Collectors.toSet());
    }
}
