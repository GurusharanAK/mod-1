package com.org.dos.support.controller.integration;

import com.org.dos.support.security.UserPrincipal;
import com.org.dos.support.request.ConnectJiraAccountRequest;
import com.org.dos.support.response.JiraConnectionStatusResponse;
import com.org.dos.support.service.integration.UserJiraConnectionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Endpoints for per-user Jira Cloud account linking & verification.
 */
@RestController
@RequestMapping("/api/v1/integrations/jira/connection")
@Tag(name = "Jira Integrations", description = "Per-user Jira Cloud account linking")
public class UserJiraConnectionController {

    private final UserJiraConnectionService connectionService;

    public UserJiraConnectionController(UserJiraConnectionService connectionService) {
        this.connectionService = connectionService;
    }

    @GetMapping("/me")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Get current user's Jira connection status")
    public ResponseEntity<JiraConnectionStatusResponse> getMyConnection(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(connectionService.getMyConnectionStatus(principal));
    }

    @PutMapping("/me")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Verify and link current user's Jira Cloud account")
    public ResponseEntity<JiraConnectionStatusResponse> connectMyAccount(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody ConnectJiraAccountRequest request) {
        return ResponseEntity.ok(connectionService.connectMyJiraAccount(principal, request));
    }

    @DeleteMapping("/me")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Disconnect current user's Jira Cloud account")
    public ResponseEntity<Void> disconnectMyAccount(
            @AuthenticationPrincipal UserPrincipal principal) {
        connectionService.disconnectMyJiraAccount(principal);
        return ResponseEntity.noContent().build();
    }
}
