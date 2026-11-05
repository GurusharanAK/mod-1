package com.org.dos.support.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.admin.dto.CreateDepartmentRequest;
import com.org.dos.support.admin.dto.CreateHolidayRequest;
import com.org.dos.support.admin.dto.UpdateConfigRequest;
import com.org.dos.support.admin.dto.UpdateSlaPolicyRequest;
import com.org.dos.support.admin.model.SystemConfiguration;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.sla.model.BusinessCalendar;
import com.org.dos.support.sla.model.SlaPolicy;
import com.org.dos.support.sla.repository.BusinessCalendarRepository;
import com.org.dos.support.sla.repository.CalendarHolidayRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.triage.repository.DepartmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Integration tests for administrative dynamic configurations, zero-hardcoded parameters,
 * department additions, SLA updates, calendar holidays, and RBAC security.
 * Traceability: FR-14, FR-38, NFR-11
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AdminConfigurationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SystemConfigurationRepository configRepository;

    @Autowired
    private DepartmentRepository departmentRepository;

    @Autowired
    private SlaPolicyRepository slaPolicyRepository;

    @Autowired
    private BusinessCalendarRepository calendarRepository;

    @Autowired
    private CalendarHolidayRepository holidayRepository;

    @Autowired
    private AuditLogRepository auditRepository;

    private User admin;
    private User agent;
    private BusinessCalendar calendar;
    private SlaPolicy policy;

    @BeforeEach
    void setUp() {
        admin = userRepository.findByUsername("admin").orElseGet(() ->
                userRepository.save(new User("admin", "hash", "EMP-999", "Admin Dave", "admin@dos.local",
                        "IT", "HQ", "Director", "999", Set.of(Role.ROLE_ADMINISTRATOR))));

        agent = userRepository.findByUsername("agent").orElseGet(() ->
                userRepository.save(new User("agent", "hash", "EMP-200", "Bob", "agent@dos.local",
                        "Support", "HQ", "Mgr", "456", Set.of(Role.ROLE_SUPPORT_AGENT))));

        calendar = calendarRepository.findByIsDefaultTrue().orElseGet(() ->
                calendarRepository.save(new BusinessCalendar("Default Test Calendar", "UTC", LocalTime.of(9, 0), LocalTime.of(18, 0),
                        "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY", true)));

        policy = slaPolicyRepository.findByIsDefaultTrue().orElseGet(() ->
                slaPolicyRepository.save(new SlaPolicy("Default Test Policy", "SLA Test", calendar, true)));

        configRepository.save(new SystemConfiguration(
                "attachment.max-count",
                "5",
                "INTEGER",
                "Max attachment count",
                "SYSTEM"
        ));
    }

    @Test
    @DisplayName("FR-38: Administrator updates runtime system configuration without code releases")
    void shouldUpdateSystemConfiguration() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(admin);

        UpdateConfigRequest req = new UpdateConfigRequest("10", "Increased limit for Q4 audits");

        mockMvc.perform(put("/api/v1/admin/configs/attachment.max-count")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configKey", is("attachment.max-count")))
                .andExpect(jsonPath("$.configValue", is("10")))
                .andExpect(jsonPath("$.updatedBy", is("admin")));

        SystemConfiguration updated = configRepository.findByConfigKey("attachment.max-count").orElseThrow();
        assertEquals("10", updated.getConfigValue());

        // Verify audit log entry was created
        assertTrue(auditRepository.findAll().stream().anyMatch(a -> "attachment.max-count".equals(a.getEntityId())));
    }

    @Test
    @DisplayName("FR-07/FR-38: Administrator registers new resolver department dynamically")
    void shouldRegisterNewDepartment() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(admin);

        CreateDepartmentRequest req = new CreateDepartmentRequest(
                "DATA_ENG",
                "Data Engineering Team",
                "Data pipelines, BigQuery, Airflow, and ETL issues"
        );

        mockMvc.perform(post("/api/v1/admin/departments")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code", is("DATA_ENG")))
                .andExpect(jsonPath("$.name", is("Data Engineering Team")))
                .andExpect(jsonPath("$.isActive", is(true)));

        assertTrue(departmentRepository.findByCodeIgnoreCase("DATA_ENG").isPresent());
    }

    @Test
    @DisplayName("FR-14/FR-38: Administrator adds official holiday to business calendar")
    void shouldAddCalendarHoliday() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(admin);

        CreateHolidayRequest req = new CreateHolidayRequest(
                calendar.getId(),
                LocalDate.of(2026, 12, 25),
                "Christmas Day"
        );

        mockMvc.perform(post("/api/v1/admin/calendars/holidays")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.holidayName", is("Christmas Day")))
                .andExpect(jsonPath("$.calendarId", is(calendar.getId().intValue())));

        assertFalse(holidayRepository.findByCalendarId(calendar.getId()).isEmpty());
    }

    @Test
    @DisplayName("FR-38: Administrator modifies SLA policy")
    void shouldUpdateSlaPolicy() throws Exception {
        String token = jwtTokenProvider.generateAccessToken(admin);

        UpdateSlaPolicyRequest req = new UpdateSlaPolicyRequest(
                "Updated Enterprise SLA",
                "Tighter turnaround for enterprise clients",
                calendar.getId(),
                true,
                true
        );

        mockMvc.perform(put("/api/v1/admin/sla-policies/" + policy.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policyName", is("Updated Enterprise SLA")));

        SlaPolicy updated = slaPolicyRepository.findById(policy.getId()).orElseThrow();
        assertEquals("Updated Enterprise SLA", updated.getPolicyName());
    }

    @Test
    @DisplayName("FR-41: Non-administrator roles are strictly forbidden (HTTP 403) from accessing admin endpoints")
    void shouldDenyNonAdminFromConfigEndpoints() throws Exception {
        String agentToken = jwtTokenProvider.generateAccessToken(agent);

        UpdateConfigRequest req = new UpdateConfigRequest("20", "Unauthorized attempt");

        mockMvc.perform(put("/api/v1/admin/configs/attachment.max-count")
                        .header("Authorization", "Bearer " + agentToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isForbidden());
    }
}
