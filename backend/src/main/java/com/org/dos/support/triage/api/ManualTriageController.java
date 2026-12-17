package com.org.dos.support.triage.api;

import com.org.dos.support.admin.dto.DepartmentResponse;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.dto.TriageDetailsResponse;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.service.TriageService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Controller for Support Agent manual triage queue management,
 * AI classification inspection, and human overrides.
 * Traceability: FR-09, FR-10, FR-31, FR-41
 */
@RestController
@RequestMapping("/api/v1/triage")
@Tag(name = "Triage", description = "Endpoints for AI triage inspection, manual review queue, and human overrides")
@SecurityRequirement(name = "bearerAuth")
public class ManualTriageController {

    private final TriageService triageService;
    private final DepartmentRepository departmentRepository;
    private final UserRepository userRepository;
    private final UserContext userContext;

    public ManualTriageController(
            TriageService triageService,
            DepartmentRepository departmentRepository,
            UserRepository userRepository,
            UserContext userContext) {
        this.triageService = triageService;
        this.departmentRepository = departmentRepository;
        this.userRepository = userRepository;
        this.userContext = userContext;
    }

    @GetMapping("/manual-queue")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'ADMINISTRATOR')")
    @Operation(summary = "List manual triage review queue (FR-31)", description = "Returns tickets with low AI confidence or triage failures requiring human review")
    public ResponseEntity<Page<TicketResponse>> getManualQueue(@PageableDefault(size = 20) Pageable pageable) {
        Page<TicketResponse> queue = triageService.getManualTriageQueue(pageable);
        return ResponseEntity.ok(queue);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Get AI triage details for a ticket (FR-09)", description = "Returns confidence score, rationale, extracted symptoms, and model metadata")
    public ResponseEntity<TriageDetailsResponse> getTriageDetails(@PathVariable Long id) {
        TriageDetailsResponse details = triageService.getTriageDetails(id);
        return ResponseEntity.ok(details);
    }

    @PostMapping("/{id}/override")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'ADMINISTRATOR')")
    @Operation(summary = "Override AI triage classification (FR-10)", description = "Allows support agents to override department, priority, or category with mandatory reason")
    public ResponseEntity<TicketResponse> overrideTriage(
            @PathVariable Long id,
            @Valid @RequestBody ManualTriageOverrideRequest request) {
        User agent = getCurrentUser();
        TicketResponse updated = triageService.overrideTriage(id, request, agent);
        return ResponseEntity.ok(updated);
    }

    @PostMapping("/{id}/confirm")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'ADMINISTRATOR')")
    @Operation(summary = "Confirm AI triage recommendation (FR-10, FR-31)", description = "Confirms low-confidence AI recommendation as-is and moves ticket to TRIAGED status")
    public ResponseEntity<TicketResponse> confirmTriage(@PathVariable Long id) {
        User agent = getCurrentUser();
        TicketResponse updated = triageService.confirmAiTriage(id, agent);
        return ResponseEntity.ok(updated);
    }

    @GetMapping("/departments")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "List active departments (FR-07)", description = "Returns allowed resolver departments for selection in manual override")
    public ResponseEntity<List<DepartmentResponse>> getActiveDepartments() {
        List<DepartmentResponse> departments = departmentRepository.findByIsActiveTrue().stream()
                .map(d -> new DepartmentResponse(d.getId(), d.getCode(), d.getName(), d.getDescription(), d.isActive(), d.getJiraProjectKey()))
                .toList();
        return ResponseEntity.ok(departments);
    }

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "User not found"));
    }
}
