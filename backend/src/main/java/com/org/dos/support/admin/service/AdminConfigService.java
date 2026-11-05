package com.org.dos.support.admin.service;

import com.org.dos.support.admin.dto.*;
import com.org.dos.support.admin.model.SystemConfiguration;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.sla.model.BusinessCalendar;
import com.org.dos.support.sla.model.CalendarHoliday;
import com.org.dos.support.sla.model.SlaPolicy;
import com.org.dos.support.sla.repository.BusinessCalendarRepository;
import com.org.dos.support.sla.repository.CalendarHolidayRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Service managing dynamic admin configurations, zero-hardcoded rules,
 * Redis cache eviction, and audit trail event logging.
 * Traceability: FR-14, FR-26, FR-38, NFR-11
 */
@Service
public class AdminConfigService {

    private static final Logger log = LoggerFactory.getLogger(AdminConfigService.class);

    private final SystemConfigurationRepository configRepository;
    private final DepartmentRepository departmentRepository;
    private final SlaPolicyRepository slaPolicyRepository;
    private final BusinessCalendarRepository calendarRepository;
    private final CalendarHolidayRepository holidayRepository;
    private final AuditService auditService;
    private final StringRedisTemplate redisTemplate;

    public AdminConfigService(
            SystemConfigurationRepository configRepository,
            DepartmentRepository departmentRepository,
            SlaPolicyRepository slaPolicyRepository,
            BusinessCalendarRepository calendarRepository,
            CalendarHolidayRepository holidayRepository,
            AuditService auditService,
            @Autowired(required = false) StringRedisTemplate redisTemplate) {
        this.configRepository = configRepository;
        this.departmentRepository = departmentRepository;
        this.slaPolicyRepository = slaPolicyRepository;
        this.calendarRepository = calendarRepository;
        this.holidayRepository = holidayRepository;
        this.auditService = auditService;
        this.redisTemplate = redisTemplate;
    }

    // --- System Configurations (FR-38) ---

    @Transactional(readOnly = true)
    public List<SystemConfigResponse> getAllConfigs() {
        return configRepository.findAll().stream()
                .map(this::toConfigDto)
                .toList();
    }

    @Transactional
    public SystemConfigResponse updateConfig(String configKey, UpdateConfigRequest request, User actor) {
        SystemConfiguration config = configRepository.findByConfigKey(configKey)
                .orElseGet(() -> new SystemConfiguration(configKey, request.configValue(), "STRING", null, actor.getUsername()));

        String oldValue = config.getConfigValue();
        config.setConfigValue(request.configValue());
        config.setUpdatedBy(actor.getUsername());
        config.setUpdatedAt(Instant.now());
        config = configRepository.save(config);

        // Evict Redis Cache
        evictCache("dos:config:" + configKey);

        // Record Audit Trail (FR-26)
        auditService.logEvent(
                "CONFIG",
                configKey,
                "UPDATE",
                actor.getUsername(),
                "USER",
                "ROLE_ADMINISTRATOR",
                String.format("{\"oldValue\":\"%s\",\"newValue\":\"%s\",\"reason\":\"%s\"}",
                        oldValue, request.configValue(), request.reason() != null ? request.reason() : "")
        );

        log.info("System configuration [{}] updated by [{}] to [{}]", configKey, actor.getUsername(), request.configValue());
        return toConfigDto(config);
    }

    // --- Departments (FR-07, FR-38) ---

    @Transactional(readOnly = true)
    public List<DepartmentResponse> getAllDepartments() {
        return departmentRepository.findAll().stream()
                .map(d -> new DepartmentResponse(d.getId(), d.getCode(), d.getName(), d.getDescription(), d.isActive()))
                .toList();
    }

    @Transactional
    public DepartmentResponse createDepartment(CreateDepartmentRequest request, User actor) {
        if (departmentRepository.findByCodeIgnoreCase(request.code()).isPresent()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Department code already exists: " + request.code());
        }

        Department dept = new Department(request.code(), request.name(), request.description());
        dept = departmentRepository.save(dept);

        evictCache("dos:departments:all");

        auditService.logEvent(
                "DEPARTMENT",
                dept.getCode(),
                "CREATE",
                actor.getUsername(),
                "USER",
                "ROLE_ADMINISTRATOR",
                String.format("{\"code\":\"%s\",\"name\":\"%s\"}", dept.getCode(), dept.getName())
        );

        log.info("Department [{}] created by [{}]", dept.getCode(), actor.getUsername());
        return new DepartmentResponse(dept.getId(), dept.getCode(), dept.getName(), dept.getDescription(), dept.isActive());
    }

    // --- SLA Policies (FR-14, FR-38) ---

    @Transactional(readOnly = true)
    public List<SlaPolicyResponse> getAllSlaPolicies() {
        return slaPolicyRepository.findAll().stream()
                .map(p -> new SlaPolicyResponse(
                        p.getId(),
                        p.getPolicyName(),
                        p.getDescription(),
                        p.getCalendar() != null ? p.getCalendar().getId() : null,
                        p.isDefault(),
                        p.isActive()
                ))
                .toList();
    }

    @Transactional
    public SlaPolicyResponse updateSlaPolicy(Long id, UpdateSlaPolicyRequest request, User actor) {
        SlaPolicy policy = slaPolicyRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "SLA policy not found: " + id));

        policy.setPolicyName(request.policyName());
        policy.setDescription(request.description());
        if (request.calendarId() != null) {
            BusinessCalendar calendar = calendarRepository.findById(request.calendarId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Calendar not found: " + request.calendarId()));
            policy.setCalendar(calendar);
        }
        if (request.isDefault() != null) policy.setDefault(request.isDefault());
        if (request.isActive() != null) policy.setActive(request.isActive());

        policy = slaPolicyRepository.save(policy);

        evictCache("dos:sla:policies");

        auditService.logEvent(
                "SLA_POLICY",
                String.valueOf(id),
                "UPDATE",
                actor.getUsername(),
                "USER",
                "ROLE_ADMINISTRATOR",
                String.format("{\"name\":\"%s\",\"active\":%b}", policy.getPolicyName(), policy.isActive())
        );

        log.info("SLA policy [{}] updated by [{}]", id, actor.getUsername());
        return new SlaPolicyResponse(
                policy.getId(),
                policy.getPolicyName(),
                policy.getDescription(),
                policy.getCalendar() != null ? policy.getCalendar().getId() : null,
                policy.isDefault(),
                policy.isActive()
        );
    }

    // --- Calendar Holidays (FR-14, FR-38) ---

    @Transactional(readOnly = true)
    public List<HolidayResponse> getAllHolidays(Long calendarId) {
        return holidayRepository.findByCalendarId(calendarId).stream()
                .map(h -> new HolidayResponse(h.getId(), h.getCalendar().getId(), h.getHolidayDate(), h.getHolidayName()))
                .toList();
    }

    @Transactional
    public HolidayResponse addHoliday(CreateHolidayRequest request, User actor) {
        BusinessCalendar calendar = calendarRepository.findById(request.calendarId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Calendar not found: " + request.calendarId()));

        CalendarHoliday holiday = new CalendarHoliday(calendar, request.holidayDate(), request.holidayName());
        holiday = holidayRepository.save(holiday);

        evictCache("dos:calendar:" + request.calendarId() + ":holidays");

        auditService.logEvent(
                "CALENDAR_HOLIDAY",
                String.valueOf(holiday.getId()),
                "CREATE",
                actor.getUsername(),
                "USER",
                "ROLE_ADMINISTRATOR",
                String.format("{\"date\":\"%s\",\"name\":\"%s\"}", holiday.getHolidayDate(), holiday.getHolidayName())
        );

        log.info("Holiday [{}] on [{}] added to calendar [{}] by [{}]",
                holiday.getHolidayName(), holiday.getHolidayDate(), calendar.getId(), actor.getUsername());
        return new HolidayResponse(holiday.getId(), calendar.getId(), holiday.getHolidayDate(), holiday.getHolidayName());
    }

    private void evictCache(String key) {
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(key);
                log.debug("Evicted Redis cache key: {}", key);
            } catch (Exception ex) {
                log.warn("Failed to evict Redis cache key [{}]: {}", key, ex.getMessage());
            }
        }
    }

    private SystemConfigResponse toConfigDto(SystemConfiguration config) {
        return new SystemConfigResponse(
                config.getConfigKey(),
                config.getConfigValue(),
                config.getValueType(),
                config.getDescription(),
                config.getUpdatedBy(),
                config.getUpdatedAt()
        );
    }
}
