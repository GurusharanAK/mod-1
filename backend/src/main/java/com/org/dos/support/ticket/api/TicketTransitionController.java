package com.org.dos.support.ticket.api;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.dto.StatusTransitionRequest;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.dto.TicketStatusHistoryResponse;
import com.org.dos.support.ticket.statemachine.TicketStateMachineService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * REST controller for ticket lifecycle transitions and status history audit trail.
 * Traceability: FR-13, FR-18, FR-19, FR-20, FR-32, FR-33, FR-34, FR-41
 */
@RestController
@RequestMapping("/api/v1/tickets")
@Tag(name = "Ticket Transitions", description = "State machine transitions and audit history for ticket lifecycle")
@SecurityRequirement(name = "bearerAuth")
public class TicketTransitionController {

    private final TicketStateMachineService stateMachineService;
    private final UserRepository userRepository;
    private final UserContext userContext;

    public TicketTransitionController(
            TicketStateMachineService stateMachineService,
            UserRepository userRepository,
            UserContext userContext) {
        this.stateMachineService = stateMachineService;
        this.userRepository = userRepository;
        this.userContext = userContext;
    }

    /**
     * Executes a lifecycle state transition on a ticket, enforcing the state machine and RBAC rules.
     * Traceability: FR-13, FR-18, FR-19, FR-32, FR-33, FR-34
     */
    @PostMapping("/{id}/transitions")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(
            summary = "Transition ticket status (FR-18, FR-19, FR-32, FR-33, FR-34)",
            description = "Executes a lifecycle transition using the 12-state state machine. " +
                    "RBAC is enforced: requesters may only cancel/confirm/reopen their own tickets; " +
                    "resolvers may start/resolve work; agents and admins have broader permissions. " +
                    "Resolution requires resolutionSummary and rootCauseCategory (FR-19). " +
                    "CANCELLED/REJECTED/DUPLICATE require a reason (FR-34)."
    )
    public ResponseEntity<TicketResponse> transitionTicket(
            @PathVariable Long id,
            @Valid @RequestBody StatusTransitionRequest request) {
        User actor = getCurrentUser();
        TicketResponse result = stateMachineService.transitionTicket(id, request, actor);
        return ResponseEntity.ok(result);
    }

    /**
     * Returns the full chronological lifecycle transition history for a ticket.
     * Traceability: FR-13
     */
    @GetMapping("/{id}/history")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(
            summary = "Get ticket transition history (FR-13)",
            description = "Returns all lifecycle transitions in chronological order, including actor, reason, and timestamps."
    )
    public ResponseEntity<List<TicketStatusHistoryResponse>> getTicketHistory(@PathVariable Long id) {
        User actor = getCurrentUser();
        List<TicketStatusHistoryResponse> history = stateMachineService.getTicketHistory(id, actor);
        return ResponseEntity.ok(history);
    }

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "User not found"));
    }
}
