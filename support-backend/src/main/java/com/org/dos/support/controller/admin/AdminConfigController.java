package com.org.dos.support.controller.admin;

import com.org.dos.support.request.CreateDepartmentRequest;
import com.org.dos.support.request.CreateHolidayRequest;
import com.org.dos.support.response.DepartmentResponse;
import com.org.dos.support.response.HolidayResponse;
import com.org.dos.support.response.SlaPolicyResponse;
import com.org.dos.support.response.SystemConfigResponse;
import com.org.dos.support.request.UpdateConfigRequest;
import com.org.dos.support.request.UpdateSlaPolicyRequest;
import com.org.dos.support.service.admin.AdminConfigService;
import com.org.dos.support.entity.User;
import com.org.dos.support.repository.UserRepository;
import com.org.dos.support.security.UserContext;
import com.org.dos.support.security.UserPrincipal;
import com.org.dos.support.exception.BusinessException;
import com.org.dos.support.enums.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Administrative controller for runtime system configuration, zero-hardcoded rules,
 * SLA policies, departments, and holiday calendars.
 * Traceability: FR-14, FR-38, NFR-11
 */
@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Administration & Configuration", description = "Runtime configuration and metadata management without code deployments")
public class AdminConfigController {

    private final AdminConfigService adminConfigService;
    private final UserRepository userRepository;
    private final UserContext userContext;

    public AdminConfigController(
            AdminConfigService adminConfigService,
            UserRepository userRepository,
            UserContext userContext) {
        this.adminConfigService = adminConfigService;
        this.userRepository = userRepository;
        this.userContext = userContext;
    }

    // --- Configurations ---

    @GetMapping("/configs")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List all system configurations (FR-38)", description = "Retrieves all runtime business parameters")
    public ResponseEntity<List<SystemConfigResponse>> getAllConfigs() {
        return ResponseEntity.ok(adminConfigService.getAllConfigs());
    }

    @PutMapping("/configs/{key}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Update system configuration (FR-38)", description = "Updates a configuration parameter, evicts cache, and records audit trail")
    public ResponseEntity<SystemConfigResponse> updateConfig(
            @PathVariable String key,
            @Valid @RequestBody UpdateConfigRequest request) {

        User actor = getCurrentUser();
        return ResponseEntity.ok(adminConfigService.updateConfig(key, request, actor));
    }

    // --- Departments ---

    @GetMapping("/departments")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List all departments", description = "Returns active and inactive resolver departments")
    public ResponseEntity<List<DepartmentResponse>> getAllDepartments() {
        return ResponseEntity.ok(adminConfigService.getAllDepartments());
    }

    @PostMapping("/departments")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Create department (FR-38)", description = "Registers a new resolver department without code releases")
    public ResponseEntity<DepartmentResponse> createDepartment(@Valid @RequestBody CreateDepartmentRequest request) {
        User actor = getCurrentUser();
        return ResponseEntity.status(HttpStatus.CREATED).body(adminConfigService.createDepartment(request, actor));
    }

    // --- SLA Policies ---

    @GetMapping("/sla-policies")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List SLA policies (FR-14, FR-38)", description = "Retrieves all configured SLA policies")
    public ResponseEntity<List<SlaPolicyResponse>> getAllSlaPolicies() {
        return ResponseEntity.ok(adminConfigService.getAllSlaPolicies());
    }

    @PutMapping("/sla-policies/{id}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Update SLA policy (FR-38)", description = "Modifies SLA targets, defaults, or activation status")
    public ResponseEntity<SlaPolicyResponse> updateSlaPolicy(
            @PathVariable Long id,
            @Valid @RequestBody UpdateSlaPolicyRequest request) {

        User actor = getCurrentUser();
        return ResponseEntity.ok(adminConfigService.updateSlaPolicy(id, request, actor));
    }

    // --- Calendar Holidays ---

    @GetMapping("/calendars/{calendarId}/holidays")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List calendar holidays (FR-14)", description = "Retrieves official holidays for a business calendar")
    public ResponseEntity<List<HolidayResponse>> getHolidays(@PathVariable Long calendarId) {
        return ResponseEntity.ok(adminConfigService.getAllHolidays(calendarId));
    }

    @PostMapping("/calendars/holidays")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Add holiday (FR-14, FR-38)", description = "Adds a company holiday to exclude from SLA business hours calculation")
    public ResponseEntity<HolidayResponse> addHoliday(@Valid @RequestBody CreateHolidayRequest request) {
        User actor = getCurrentUser();
        return ResponseEntity.status(HttpStatus.CREATED).body(adminConfigService.addHoliday(request, actor));
    }

    @DeleteMapping("/calendars/holidays/{id}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Delete calendar holiday (FR-14, FR-38)")
    public ResponseEntity<Void> deleteHoliday(@PathVariable Long id) {
        adminConfigService.deleteHoliday(id, getCurrentUser());
        return ResponseEntity.noContent().build();
    }

    // --- Extended Departments, Routing Rules, SLA Targets, Calendars, Notifications & Queue DLQ (P1 §3.5) ---

    @PutMapping("/departments/{id}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Update or toggle a department (FR-07, FR-38)")
    public ResponseEntity<DepartmentResponse> updateDepartment(
            @PathVariable Long id,
            @Valid @RequestBody com.org.dos.support.request.UpdateDepartmentRequest request) {
        return ResponseEntity.ok(adminConfigService.updateDepartment(id, request, getCurrentUser()));
    }

    @GetMapping("/routing-rules")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List department routing rules")
    public ResponseEntity<List<com.org.dos.support.response.RoutingRuleResponse>> getRoutingRules() {
        return ResponseEntity.ok(adminConfigService.getAllRoutingRules());
    }

    @PostMapping("/routing-rules")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Create department routing rule")
    public ResponseEntity<com.org.dos.support.response.RoutingRuleResponse> createRoutingRule(
            @Valid @RequestBody com.org.dos.support.request.RoutingRuleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminConfigService.createRoutingRule(request, getCurrentUser()));
    }

    @PutMapping("/routing-rules/{id}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Update department routing rule")
    public ResponseEntity<com.org.dos.support.response.RoutingRuleResponse> updateRoutingRule(
            @PathVariable Long id,
            @Valid @RequestBody com.org.dos.support.request.RoutingRuleRequest request) {
        return ResponseEntity.ok(adminConfigService.updateRoutingRule(id, request, getCurrentUser()));
    }

    @DeleteMapping("/routing-rules/{id}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Delete department routing rule")
    public ResponseEntity<Void> deleteRoutingRule(@PathVariable Long id) {
        adminConfigService.deleteRoutingRule(id, getCurrentUser());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/sla-policies")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Create SLA policy")
    public ResponseEntity<SlaPolicyResponse> createSlaPolicy(
            @Valid @RequestBody com.org.dos.support.request.CreateSlaPolicyRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminConfigService.createSlaPolicy(request, getCurrentUser()));
    }

    @PutMapping("/sla-policies/{id}/targets")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Upsert SLA policy targets by priority")
    public ResponseEntity<List<com.org.dos.support.response.SlaPolicyTargetResponse>> upsertSlaPolicyTargets(
            @PathVariable Long id,
            @Valid @RequestBody List<com.org.dos.support.request.SlaPolicyTargetRequest> targets) {
        return ResponseEntity.ok(adminConfigService.upsertSlaPolicyTargets(id, targets, getCurrentUser()));
    }

    @GetMapping("/calendars")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List business calendars")
    public ResponseEntity<List<com.org.dos.support.response.BusinessCalendarResponse>> getCalendars() {
        return ResponseEntity.ok(adminConfigService.getAllCalendars());
    }

    @PostMapping("/calendars")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Create business calendar")
    public ResponseEntity<com.org.dos.support.response.BusinessCalendarResponse> createCalendar(
            @Valid @RequestBody com.org.dos.support.request.BusinessCalendarRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminConfigService.createCalendar(request, getCurrentUser()));
    }

    @PutMapping("/calendars/{id}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Update business calendar")
    public ResponseEntity<com.org.dos.support.response.BusinessCalendarResponse> updateCalendar(
            @PathVariable Long id,
            @Valid @RequestBody com.org.dos.support.request.BusinessCalendarRequest request) {
        return ResponseEntity.ok(adminConfigService.updateCalendar(id, request, getCurrentUser()));
    }

    @GetMapping("/notification-rules")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List notification rules")
    public ResponseEntity<List<com.org.dos.support.response.NotificationRuleResponse>> getNotificationRules() {
        return ResponseEntity.ok(adminConfigService.getAllNotificationRules());
    }

    @PostMapping("/notification-rules")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Create notification rule")
    public ResponseEntity<com.org.dos.support.response.NotificationRuleResponse> createNotificationRule(
            @Valid @RequestBody com.org.dos.support.request.NotificationRuleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminConfigService.createNotificationRule(request, getCurrentUser()));
    }

    @PutMapping("/notification-rules/{id}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Update notification rule")
    public ResponseEntity<com.org.dos.support.response.NotificationRuleResponse> updateNotificationRule(
            @PathVariable Long id,
            @Valid @RequestBody com.org.dos.support.request.NotificationRuleRequest request) {
        return ResponseEntity.ok(adminConfigService.updateNotificationRule(id, request, getCurrentUser()));
    }

    @DeleteMapping("/notification-rules/{id}")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Delete notification rule")
    public ResponseEntity<Void> deleteNotificationRule(@PathVariable Long id) {
        adminConfigService.deleteNotificationRule(id, getCurrentUser());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/queue/dead-letter")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List queue dead-letter jobs")
    public ResponseEntity<org.springframework.data.domain.Page<com.org.dos.support.response.DeadLetterJobResponse>> getDeadLetterJobs(
            @org.springframework.data.web.PageableDefault(size = 20) org.springframework.data.domain.Pageable pageable) {
        return ResponseEntity.ok(adminConfigService.getDeadLetterJobs(pageable));
    }

    @PostMapping("/queue/dead-letter/{jobId}/replay")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Replay a dead-letter queue job")
    public ResponseEntity<com.org.dos.support.response.DeadLetterJobResponse> replayDeadLetterJob(
            @PathVariable String jobId) {
        return ResponseEntity.ok(adminConfigService.replayDeadLetterJob(jobId, getCurrentUser()));
    }

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found"));
    }
}
