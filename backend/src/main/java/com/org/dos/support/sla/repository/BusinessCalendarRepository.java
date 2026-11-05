package com.org.dos.support.sla.repository;

import com.org.dos.support.sla.model.BusinessCalendar;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for BusinessCalendar entity.
 * Traceability: FR-14, FR-38
 */
@Repository
public interface BusinessCalendarRepository extends JpaRepository<BusinessCalendar, Long> {

    Optional<BusinessCalendar> findByIsDefaultTrue();

    Optional<BusinessCalendar> findByCalendarNameIgnoreCase(String calendarName);
}
