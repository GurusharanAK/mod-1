package com.org.dos.support.sla.model;

import jakarta.persistence.*;
import java.time.LocalDate;

/**
 * Registered official holiday for a business calendar.
 * Excluded from working hour calculations.
 * Traceability: FR-14, FR-38
 */
@Entity
@Table(name = "calendar_holidays", uniqueConstraints = {
        @UniqueConstraint(name = "uk_cal_holiday", columnNames = {"calendar_id", "holiday_date"})
})
public class CalendarHoliday {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "calendar_id", nullable = false)
    private BusinessCalendar calendar;

    @Column(name = "holiday_date", nullable = false)
    private LocalDate holidayDate;

    @Column(name = "holiday_name", nullable = false, length = 100)
    private String holidayName;

    public CalendarHoliday() {}

    public CalendarHoliday(BusinessCalendar calendar, LocalDate holidayDate, String holidayName) {
        this.calendar = calendar;
        this.holidayDate = holidayDate;
        this.holidayName = holidayName;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public BusinessCalendar getCalendar() { return calendar; }
    public void setCalendar(BusinessCalendar calendar) { this.calendar = calendar; }

    public LocalDate getHolidayDate() { return holidayDate; }
    public void setHolidayDate(LocalDate holidayDate) { this.holidayDate = holidayDate; }

    public String getHolidayName() { return holidayName; }
    public void setHolidayName(String holidayName) { this.holidayName = holidayName; }
}
