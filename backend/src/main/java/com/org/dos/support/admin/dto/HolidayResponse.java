package com.org.dos.support.admin.dto;

import java.time.LocalDate;

public record HolidayResponse(
        Long id,
        Long calendarId,
        LocalDate holidayDate,
        String holidayName
) {}
