package com.org.dos.support.integration.assignment.api;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.assignment.dto.AcceptTicketRequest;
import com.org.dos.support.integration.assignment.dto.AssigneeOptionResponse;
import com.org.dos.support.integration.assignment.dto.AssignmentHistoryResponse;
import com.org.dos.support.integration.assignment.dto.EscalateTicketRequest;
import com.org.dos.support.integration.assignment.dto.ReassignTicketRequest;
import com.org.dos.support.integration.assignment.service.AssignmentService;
import com.org.dos.support.ticket.dto.TicketResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Controller for ticket reassignment, escalation, and assignment history.
 * Traceability: FR-11, FR-12, FR-17, FR-41
 */
@RestController
@Tag(name = "Assignments & Escalation", description = "Operations for ownership acceptance, reassignment, and priority escalation")
public class AssignmentController {

    private final AssignmentService assignmentService;
    private final UserRepository userRepository;
    private final UserContext userContext;

    public AssignmentController(
            AssignmentService assignmentService,
            UserRepository userRepository,
            UserContext userContext) {
        this.assignmentService = assignmentService;
        this.userRepository = userRepository;
        this.userContext = userContext;
    }

    @PostMapping("/api/v1/tickets/{ticketId}/accept")
    @PreAuthorize("hasAnyRole('RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Accept ticket ownership", description = "Atomically assigns ticket ownership to the current resolver or administrator and transitions it to IN_PROGRESS")
    public ResponseEntity<TicketResponse> acceptTicket(
            @PathVariable Long ticketId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody(required = false) AcceptTicketRequest request) {
        UserPrincipal currentUser = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        TicketResponse response = assignmentService.acceptTicket(ticketId, request, ifMatch, currentUser);
        return ResponseEntity.ok()
                .eTag("\"" + (response.version() != null ? response.version() : 0) + "\"")
                .body(response);
    }

    @PostMapping("/api/v1/assignments/{ticketId}/reassign")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Reassign ticket", description = "Reassigns a ticket to another department, team, or agent with a mandatory reason")
    public ResponseEntity<Map<String, Object>> reassignTicket(
            @PathVariable Long ticketId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody ReassignTicketRequest request) {

        User actor = getCurrentUser();
        assignmentService.reassignTicket(ticketId, request, ifMatch, actor);
        return ResponseEntity.ok(Map.of(
                "status", "REASSIGNED",
                "ticketId", ticketId
        ));
    }

    @PostMapping("/api/v1/assignments/{ticketId}/escalate")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Escalate ticket", description = "Escalates ticket priority and flags SLA risk")
    public ResponseEntity<Map<String, Object>> escalateTicket(
            @PathVariable Long ticketId,
            @RequestHeader(value = "If-Match", required = false) String ifMatch,
            @Valid @RequestBody EscalateTicketRequest request) {

        User actor = getCurrentUser();
        assignmentService.escalateTicket(ticketId, request, ifMatch, actor);
        return ResponseEntity.ok(Map.of(
                "status", "ESCALATED",
                "ticketId", ticketId
        ));
    }

    @GetMapping("/api/v1/assignments/assignees")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "List assignable users", description = "Returns active assignable users, optionally filtered by department ID")
    public ResponseEntity<List<AssigneeOptionResponse>> getAssignableUsers(
            @RequestParam(required = false) Long departmentId) {
        return ResponseEntity.ok(assignmentService.getAssignableUsers(departmentId));
    }

    @GetMapping("/api/v1/assignments/{ticketId}/history")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Get assignment history", description = "Returns complete chronological assignment and reassignment audit history")
    public ResponseEntity<List<AssignmentHistoryResponse>> getAssignmentHistory(@PathVariable Long ticketId) {
        return ResponseEntity.ok(assignmentService.getAssignmentHistory(ticketId));
    }

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found"));
    }
}
