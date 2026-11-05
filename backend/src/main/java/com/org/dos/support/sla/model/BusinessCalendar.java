package com.org.dos.support.sla.model;

import jakarta.persistence.*;
import java.time.LocalTime;

/**
 * Operating business calendar configuration.
 * Traceability: FR-14, FR-38
 */
@Entity
@Table(name = "business_calendars")
public class BusinessCalendar {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "calendar_name", nullable = false, unique = true, length = 100)
    private String calendarName;

    @Column(name = "timezone", nullable = false, length = 50)
    private String timezone = "UTC";

    @Column(name = "work_start_time", nullable = false)
    private LocalTime workStartTime = LocalTime.of(9, 0);

    @Column(name = "work_end_time", nullable = false)
    private LocalTime workEndTime = LocalTime.of(18, 0);

    @Column(name = "work_days", nullable = false, length = 100)
    private String workDays = "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY";

    @Column(name = "is_default", nullable = false)
    private boolean isDefault = false;

    public BusinessCalendar() {}

    public BusinessCalendar(String calendarName, String timezone, LocalTime workStartTime, LocalTime workEndTime, String workDays, boolean isDefault) {
        this.calendarName = calendarName;
        this.timezone = timezone;
        this.workStartTime = workStartTime;
        this.workEndTime = workEndTime;
        this.workDays = workDays;
        this.isDefault = isDefault;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getCalendarName() { return calendarName; }
    public void setCalendarName(String calendarName) { this.calendarName = calendarName; }

    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }

    public LocalTime getWorkStartTime() { return workStartTime; }
    public void setWorkStartTime(LocalTime workStartTime) { this.workStartTime = workStartTime; }

    public LocalTime getWorkEndTime() { return workEndTime; }
    public void setWorkEndTime(LocalTime workEndTime) { this.workEndTime = workEndTime; }

    public String getWorkDays() { return workDays; }
    public void setWorkDays(String workDays) { this.workDays = workDays; }

    public boolean isDefault() { return isDefault; }
    public void setDefault(boolean aDefault) { isDefault = aDefault; }
}
