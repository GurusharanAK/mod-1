package com.org.dos.support.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;

public record CreateHolidayRequest(
        @NotNull(message = "Calendar ID is required")
        Long calendarId,
        @NotNull(message = "Holiday date is required")
        LocalDate holidayDate,
        @NotBlank(message = "Holiday name is required")
        String holidayName
) {}
