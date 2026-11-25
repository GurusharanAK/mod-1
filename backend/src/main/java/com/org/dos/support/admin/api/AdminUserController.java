package com.org.dos.support.admin.api;

import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.auth.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administrator user-management endpoints.
 * Traceability: NFR-17, §3.2
 */
@RestController
@RequestMapping("/api/v1/admin/users")
@Tag(name = "Admin User Management", description = "Administrative account session revocation controls")
public class AdminUserController {

    private final AuthService authService;

    public AdminUserController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/{userId}/revoke-tokens")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Revoke all active sessions for a user")
    public ResponseEntity<Void> revokeUserTokens(
            @PathVariable Long userId,
            @AuthenticationPrincipal UserPrincipal principal) {
        authService.revokeUserTokens(userId, principal != null ? principal.getUsername() : "SYSTEM");
        return ResponseEntity.noContent().build();
    }
}
