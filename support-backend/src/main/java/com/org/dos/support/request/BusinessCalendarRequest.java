package com.org.dos.support.request;

import jakarta.validation.constraints.NotBlank;

public record BusinessCalendarRequest(
        @NotBlank(message = "Calendar name is required")
        String calendarName,
        String timezone,
        @NotBlank(message = "Work start time is required (HH:mm)")
        String workStartTime,
        @NotBlank(message = "Work end time is required (HH:mm)")
        String workEndTime,
        String workDays,
        Boolean isDefault
) {}
