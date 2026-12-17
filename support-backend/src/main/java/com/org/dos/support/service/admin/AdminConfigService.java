package com.org.dos.support.service.admin;

import com.org.dos.support.request.BusinessCalendarRequest;
import com.org.dos.support.response.BusinessCalendarResponse;
import com.org.dos.support.request.CreateDepartmentRequest;
import com.org.dos.support.request.CreateHolidayRequest;
import com.org.dos.support.request.CreateSlaPolicyRequest;
import com.org.dos.support.response.DeadLetterJobResponse;
import com.org.dos.support.response.DepartmentResponse;
import com.org.dos.support.response.HolidayResponse;
import com.org.dos.support.request.NotificationRuleRequest;
import com.org.dos.support.response.NotificationRuleResponse;
import com.org.dos.support.request.RoutingRuleRequest;
import com.org.dos.support.response.RoutingRuleResponse;
import com.org.dos.support.response.SlaPolicyResponse;
import com.org.dos.support.request.SlaPolicyTargetRequest;
import com.org.dos.support.response.SlaPolicyTargetResponse;
import com.org.dos.support.response.SystemConfigResponse;
import com.org.dos.support.request.UpdateConfigRequest;
import com.org.dos.support.request.UpdateDepartmentRequest;
import com.org.dos.support.request.UpdateSlaPolicyRequest;
import com.org.dos.support.entity.SystemConfiguration;
import com.org.dos.support.repository.SystemConfigurationRepository;
import com.org.dos.support.service.audit.AuditService;
import com.org.dos.support.entity.User;
import com.org.dos.support.exception.BusinessException;
import com.org.dos.support.enums.ErrorCode;
import com.org.dos.support.entity.BusinessCalendar;
import com.org.dos.support.entity.CalendarHoliday;
import com.org.dos.support.entity.SlaPolicy;
import com.org.dos.support.repository.BusinessCalendarRepository;
import com.org.dos.support.repository.CalendarHolidayRepository;
import com.org.dos.support.repository.SlaPolicyRepository;
import com.org.dos.support.entity.Department;
import com.org.dos.support.repository.DepartmentRepository;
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

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DynamicConfigService dynamicConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.org.dos.support.repository.RoutingRuleRepository routingRuleRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.org.dos.support.repository.NotificationRuleRepository notificationRuleRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.org.dos.support.repository.SlaPolicyTargetRepository slaPolicyTargetRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.org.dos.support.service.queue.JobQueueService jobQueueService;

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
        validateConfigValueByType(config.getValueType(), request.configValue());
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
                .map(d -> new DepartmentResponse(d.getId(), d.getCode(), d.getName(), d.getDescription(), d.isActive(), d.getJiraProjectKey()))
                .toList();
    }

    @Transactional
    public DepartmentResponse createDepartment(CreateDepartmentRequest request, User actor) {
        if (departmentRepository.findByCodeIgnoreCase(request.code()).isPresent()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Department code already exists: " + request.code());
        }

        Department dept = new Department(request.code(), request.name(), request.description());
        if (request.jiraProjectKey() != null && !request.jiraProjectKey().isBlank()) {
            dept.setJiraProjectKey(request.jiraProjectKey().trim());
        }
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
        return new DepartmentResponse(dept.getId(), dept.getCode(), dept.getName(), dept.getDescription(), dept.isActive(), dept.getJiraProjectKey());
    }

    @Transactional
    public DepartmentResponse updateDepartment(Long id, UpdateDepartmentRequest request, User actor) {
        Department dept = departmentRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Department not found: " + id));
        if (request.name() != null && !request.name().isBlank()) {
            dept.setName(request.name().trim());
        }
        if (request.description() != null) {
            dept.setDescription(request.description());
        }
        if (request.isActive() != null) {
            dept.setActive(request.isActive());
        }
        if (request.jiraProjectKey() != null) {
            dept.setJiraProjectKey(request.jiraProjectKey().isBlank() ? null : request.jiraProjectKey().trim());
        }
        dept = departmentRepository.save(dept);
        evictCache("dos:departments:all");
        auditService.logEvent(
                "DEPARTMENT",
                dept.getCode(),
                "UPDATE",
                actor.getUsername(),
                "USER",
                "ROLE_ADMINISTRATOR",
                String.format("{\"id\":%d,\"name\":\"%s\",\"active\":%b}", dept.getId(), dept.getName(), dept.isActive())
        );
        return new DepartmentResponse(dept.getId(), dept.getCode(), dept.getName(), dept.getDescription(), dept.isActive(), dept.getJiraProjectKey());
    }

    // --- Dynamic Routing Rules (FR-07, FR-38, P1 §3.5) ---

    @Transactional(readOnly = true)
    public List<RoutingRuleResponse> getAllRoutingRules() {
        if (routingRuleRepository == null) return List.of();
        return routingRuleRepository.findAllByOrderByPriorityOrderAsc().stream()
                .map(this::toRoutingRuleDto)
                .toList();
    }

    @Transactional
    public RoutingRuleResponse createRoutingRule(RoutingRuleRequest request, User actor) {
        Department dept = departmentRepository.findById(request.targetDepartmentId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Department not found: " + request.targetDepartmentId()));
        com.org.dos.support.entity.RoutingRule rule = new com.org.dos.support.entity.RoutingRule(
                request.ruleName(),
                request.categoryPattern(),
                request.keywordPattern(),
                dept,
                request.priorityOrder() != null ? request.priorityOrder() : 0,
                request.active() != null ? request.active() : true
        );
        rule = routingRuleRepository.save(rule);
        auditService.logEvent("ROUTING_RULE", String.valueOf(rule.getId()), "CREATE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"ruleName\":\"%s\"}", rule.getRuleName()));
        return toRoutingRuleDto(rule);
    }

    @Transactional
    public RoutingRuleResponse updateRoutingRule(Long id, RoutingRuleRequest request, User actor) {
        com.org.dos.support.entity.RoutingRule rule = routingRuleRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Routing rule not found: " + id));
        Department dept = departmentRepository.findById(request.targetDepartmentId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "Department not found: " + request.targetDepartmentId()));
        rule.setRuleName(request.ruleName());
        rule.setCategoryPattern(request.categoryPattern());
        rule.setKeywordPattern(request.keywordPattern());
        rule.setTargetDepartment(dept);
        if (request.priorityOrder() != null) rule.setPriorityOrder(request.priorityOrder());
        if (request.active() != null) rule.setActive(request.active());
        rule = routingRuleRepository.save(rule);
        auditService.logEvent("ROUTING_RULE", String.valueOf(id), "UPDATE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"ruleName\":\"%s\",\"active\":%b}", rule.getRuleName(), rule.isActive()));
        return toRoutingRuleDto(rule);
    }

    @Transactional
    public void deleteRoutingRule(Long id, User actor) {
        if (!routingRuleRepository.existsById(id)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Routing rule not found: " + id);
        }
        routingRuleRepository.deleteById(id);
        auditService.logEvent("ROUTING_RULE", String.valueOf(id), "DELETE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR", "{}");
    }

    private RoutingRuleResponse toRoutingRuleDto(com.org.dos.support.entity.RoutingRule rule) {
        return new RoutingRuleResponse(
                rule.getId(),
                rule.getRuleName(),
                rule.getCategoryPattern(),
                rule.getKeywordPattern(),
                rule.getTargetDepartment().getId(),
                rule.getTargetDepartment().getCode(),
                rule.getTargetDepartment().getName(),
                rule.getPriorityOrder(),
                rule.isActive()
        );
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

    @Transactional
    public SlaPolicyResponse createSlaPolicy(CreateSlaPolicyRequest request, User actor) {
        if (slaPolicyRepository.findByPolicyNameIgnoreCase(request.policyName()).isPresent()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "SLA policy name already exists: " + request.policyName());
        }
        BusinessCalendar calendar = request.calendarId() != null
                ? calendarRepository.findById(request.calendarId())
                        .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Calendar not found: " + request.calendarId()))
                : calendarRepository.findByIsDefaultTrue()
                        .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "No default calendar found"));

        SlaPolicy policy = new SlaPolicy(
                request.policyName(),
                request.description(),
                calendar,
                Boolean.TRUE.equals(request.isDefault())
        );
        policy.setActive(request.isActive() == null || request.isActive());
        policy.setDepartmentId(request.departmentId());
        policy.setSubmissionType(request.submissionType());
        if (request.priorityOrder() != null) {
            policy.setPriorityOrder(request.priorityOrder());
        }
        if (request.targets() != null) {
            for (SlaPolicyTargetRequest t : request.targets()) {
                policy.addTarget(new com.org.dos.support.entity.SlaPolicyTarget(
                        policy, t.priority(), t.responseTargetMinutes(), t.resolutionTargetMinutes(),
                        t.warningThresholdPcts(), Boolean.TRUE.equals(t.is24x7())
                ));
            }
        }
        policy = slaPolicyRepository.save(policy);
        evictCache("dos:sla:policies");
        auditService.logEvent("SLA_POLICY", String.valueOf(policy.getId()), "CREATE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"name\":\"%s\"}", policy.getPolicyName()));
        return new SlaPolicyResponse(
                policy.getId(),
                policy.getPolicyName(),
                policy.getDescription(),
                policy.getCalendar().getId(),
                policy.isDefault(),
                policy.isActive()
        );
    }

    @Transactional
    public List<SlaPolicyTargetResponse> upsertSlaPolicyTargets(
            Long policyId, List<SlaPolicyTargetRequest> targets, User actor) {
        SlaPolicy policy = slaPolicyRepository.findById(policyId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "SLA policy not found: " + policyId));
        for (SlaPolicyTargetRequest req : targets) {
            com.org.dos.support.entity.SlaPolicyTarget target = slaPolicyTargetRepository
                    .findByPolicyIdAndPriority(policyId, req.priority())
                    .orElseGet(() -> {
                        com.org.dos.support.entity.SlaPolicyTarget created = new com.org.dos.support.entity.SlaPolicyTarget(
                                policy, req.priority(), req.responseTargetMinutes(), req.resolutionTargetMinutes(),
                                req.warningThresholdPcts(), Boolean.TRUE.equals(req.is24x7())
                        );
                        policy.addTarget(created);
                        return created;
                    });
            target.setResponseTargetMinutes(req.responseTargetMinutes());
            target.setResolutionTargetMinutes(req.resolutionTargetMinutes());
            if (req.warningThresholdPcts() != null && !req.warningThresholdPcts().isBlank()) {
                target.setWarningThresholdPcts(req.warningThresholdPcts());
            }
            if (req.is24x7() != null) {
                target.set24x7(req.is24x7());
            }
            slaPolicyTargetRepository.save(target);
        }
        evictCache("dos:sla:policies");
        auditService.logEvent("SLA_POLICY", String.valueOf(policyId), "UPDATE_TARGETS",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"targetCount\":%d}", targets.size()));
        return slaPolicyRepository.findById(policyId).orElse(policy).getTargets().stream()
                .map(t -> new SlaPolicyTargetResponse(
                        t.getId(), t.getPriority(), t.getResponseTargetMinutes(),
                        t.getResolutionTargetMinutes(), t.getWarningThresholdPcts(), t.is24x7()))
                .toList();
    }

    // --- Business Calendars & Holidays (FR-14, FR-38) ---

    @Transactional(readOnly = true)
    public List<BusinessCalendarResponse> getAllCalendars() {
        return calendarRepository.findAll().stream()
                .map(c -> new BusinessCalendarResponse(
                        c.getId(), c.getCalendarName(), c.getTimezone(),
                        c.getWorkStartTime().toString(), c.getWorkEndTime().toString(),
                        c.getWorkDays(), c.isDefault()))
                .toList();
    }

    @Transactional
    public BusinessCalendarResponse createCalendar(BusinessCalendarRequest request, User actor) {
        if (calendarRepository.findByCalendarNameIgnoreCase(request.calendarName()).isPresent()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Calendar name already exists: " + request.calendarName());
        }
        java.time.LocalTime start = java.time.LocalTime.parse(request.workStartTime());
        java.time.LocalTime end = java.time.LocalTime.parse(request.workEndTime());
        if (!start.isBefore(end)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "workStartTime must be before workEndTime");
        }
        BusinessCalendar cal = new BusinessCalendar(
                request.calendarName(),
                request.timezone() != null && !request.timezone().isBlank() ? request.timezone() : "UTC",
                start,
                end,
                request.workDays() != null && !request.workDays().isBlank()
                        ? request.workDays()
                        : "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY",
                Boolean.TRUE.equals(request.isDefault())
        );
        cal = calendarRepository.save(cal);
        auditService.logEvent("BUSINESS_CALENDAR", String.valueOf(cal.getId()), "CREATE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"name\":\"%s\"}", cal.getCalendarName()));
        return new BusinessCalendarResponse(
                cal.getId(), cal.getCalendarName(), cal.getTimezone(),
                cal.getWorkStartTime().toString(), cal.getWorkEndTime().toString(),
                cal.getWorkDays(), cal.isDefault());
    }

    @Transactional
    public BusinessCalendarResponse updateCalendar(Long id, BusinessCalendarRequest request, User actor) {
        BusinessCalendar cal = calendarRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Calendar not found: " + id));
        if (request.calendarName() != null && !request.calendarName().isBlank()) cal.setCalendarName(request.calendarName());
        if (request.timezone() != null && !request.timezone().isBlank()) cal.setTimezone(request.timezone());
        if (request.workStartTime() != null && !request.workStartTime().isBlank()) {
            cal.setWorkStartTime(java.time.LocalTime.parse(request.workStartTime()));
        }
        if (request.workEndTime() != null && !request.workEndTime().isBlank()) {
            cal.setWorkEndTime(java.time.LocalTime.parse(request.workEndTime()));
        }
        if (!cal.getWorkStartTime().isBefore(cal.getWorkEndTime())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "workStartTime must be before workEndTime");
        }
        if (request.workDays() != null && !request.workDays().isBlank()) cal.setWorkDays(request.workDays());
        if (request.isDefault() != null) cal.setDefault(request.isDefault());
        cal = calendarRepository.save(cal);
        auditService.logEvent("BUSINESS_CALENDAR", String.valueOf(id), "UPDATE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"name\":\"%s\"}", cal.getCalendarName()));
        return new BusinessCalendarResponse(
                cal.getId(), cal.getCalendarName(), cal.getTimezone(),
                cal.getWorkStartTime().toString(), cal.getWorkEndTime().toString(),
                cal.getWorkDays(), cal.isDefault());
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

    @Transactional
    public void deleteHoliday(Long id, User actor) {
        CalendarHoliday holiday = holidayRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Holiday not found: " + id));
        Long calendarId = holiday.getCalendar().getId();
        holidayRepository.delete(holiday);
        evictCache("dos:calendar:" + calendarId + ":holidays");
        auditService.logEvent("CALENDAR_HOLIDAY", String.valueOf(id), "DELETE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"calendarId\":%d}", calendarId));
    }

    // --- Notification Rules (FR-25, FR-38, P1 §3.5) ---

    @Transactional(readOnly = true)
    public List<NotificationRuleResponse> getAllNotificationRules() {
        if (notificationRuleRepository == null) return List.of();
        return notificationRuleRepository.findAll().stream()
                .map(this::toNotificationRuleDto)
                .toList();
    }

    @Transactional
    public NotificationRuleResponse createNotificationRule(NotificationRuleRequest request, User actor) {
        com.org.dos.support.entity.NotificationRule rule =
                new com.org.dos.support.entity.NotificationRule(
                        request.ruleName(),
                        request.eventType().trim().toUpperCase(),
                        request.channel().trim().toUpperCase(),
                        request.recipientSpec().trim(),
                        request.active() == null || request.active()
                );
        rule = notificationRuleRepository.save(rule);
        auditService.logEvent("NOTIFICATION_RULE", String.valueOf(rule.getId()), "CREATE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"eventType\":\"%s\",\"channel\":\"%s\"}", rule.getEventType(), rule.getChannel()));
        return toNotificationRuleDto(rule);
    }

    @Transactional
    public NotificationRuleResponse updateNotificationRule(Long id, NotificationRuleRequest request, User actor) {
        com.org.dos.support.entity.NotificationRule rule = notificationRuleRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Notification rule not found: " + id));
        rule.setRuleName(request.ruleName());
        rule.setEventType(request.eventType().trim().toUpperCase());
        rule.setChannel(request.channel().trim().toUpperCase());
        rule.setRecipientSpec(request.recipientSpec().trim());
        if (request.active() != null) {
            rule.setActive(request.active());
        }
        rule = notificationRuleRepository.save(rule);
        auditService.logEvent("NOTIFICATION_RULE", String.valueOf(id), "UPDATE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"eventType\":\"%s\",\"active\":%b}", rule.getEventType(), rule.isActive()));
        return toNotificationRuleDto(rule);
    }

    @Transactional
    public void deleteNotificationRule(Long id, User actor) {
        if (!notificationRuleRepository.existsById(id)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Notification rule not found: " + id);
        }
        notificationRuleRepository.deleteById(id);
        auditService.logEvent("NOTIFICATION_RULE", String.valueOf(id), "DELETE",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR", "{}");
    }

    private NotificationRuleResponse toNotificationRuleDto(com.org.dos.support.entity.NotificationRule rule) {
        return new NotificationRuleResponse(
                rule.getId(),
                rule.getRuleName(),
                rule.getEventType(),
                rule.getChannel(),
                rule.getRecipientSpec(),
                rule.isActive(),
                rule.getCreatedAt()
        );
    }

    // --- Queue Dead-Letter Replay (NFR-16, P1 §3.5) ---

    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<DeadLetterJobResponse> getDeadLetterJobs(
            org.springframework.data.domain.Pageable pageable) {
        if (jobQueueService == null) {
            return org.springframework.data.domain.Page.empty(pageable);
        }
        return jobQueueService.getDeadLetterJobs(pageable)
                .map(j -> new DeadLetterJobResponse(
                        j.getId(),
                        j.getJobId(),
                        j.getQueueName(),
                        j.getStatus().name(),
                        j.getRetryCount(),
                        j.getMaxRetries(),
                        j.getErrorMessage(),
                        j.getCreatedAt(),
                        j.getUpdatedAt()
                ));
    }

    @Transactional
    public DeadLetterJobResponse replayDeadLetterJob(String jobId, User actor) {
        if (jobQueueService == null) {
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "JobQueueService unavailable");
        }
        com.org.dos.support.entity.JobQueueBackup replayed = jobQueueService.replayDeadLetterJob(jobId);
        auditService.logEvent("QUEUE_DLQ", jobId, "REPLAY",
                actor.getUsername(), "USER", "ROLE_ADMINISTRATOR",
                String.format("{\"queue\":\"%s\"}", replayed.getQueueName()));
        return new DeadLetterJobResponse(
                replayed.getId(),
                replayed.getJobId(),
                replayed.getQueueName(),
                replayed.getStatus().name(),
                replayed.getRetryCount(),
                replayed.getMaxRetries(),
                replayed.getErrorMessage(),
                replayed.getCreatedAt(),
                replayed.getUpdatedAt()
        );
    }

    private void validateConfigValueByType(String valueType, String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Configuration value cannot be blank");
        }
        String type = valueType != null ? valueType.trim().toUpperCase() : "STRING";
        try {
            switch (type) {
                case "INTEGER" -> Long.parseLong(value.trim());
                case "DECIMAL" -> new java.math.BigDecimal(value.trim());
                case "BOOLEAN" -> {
                    String lower = value.trim().toLowerCase();
                    if (!"true".equals(lower) && !"false".equals(lower)) {
                        throw new IllegalArgumentException("Expected boolean true/false");
                    }
                }
                default -> { /* STRING */ }
            }
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "Invalid value '" + value + "' for type " + type);
        }
    }

    private void evictCache(String key) {
        if (key != null && key.startsWith("dos:config:") && dynamicConfigService != null) {
            dynamicConfigService.evict(key.substring("dos:config:".length()));
        }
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
