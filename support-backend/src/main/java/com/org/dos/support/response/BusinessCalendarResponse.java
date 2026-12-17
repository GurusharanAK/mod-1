package com.org.dos.support.response;

public record BusinessCalendarResponse(
        Long id,
        String calendarName,
        String timezone,
        String workStartTime,
        String workEndTime,
        String workDays,
        boolean isDefault
) {}
