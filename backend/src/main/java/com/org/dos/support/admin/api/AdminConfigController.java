package com.org.dos.support.admin.api;

import com.org.dos.support.admin.dto.*;
import com.org.dos.support.admin.service.AdminConfigService;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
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

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found"));
    }
}
