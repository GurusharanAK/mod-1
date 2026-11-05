package com.org.dos.support.sla.repository;

import com.org.dos.support.sla.model.CalendarHoliday;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

/**
 * Repository for CalendarHoliday entity.
 * Traceability: FR-14, FR-38
 */
@Repository
public interface CalendarHolidayRepository extends JpaRepository<CalendarHoliday, Long> {

    List<CalendarHoliday> findByCalendarId(Long calendarId);

    boolean existsByCalendarIdAndHolidayDate(Long calendarId, LocalDate holidayDate);
}
