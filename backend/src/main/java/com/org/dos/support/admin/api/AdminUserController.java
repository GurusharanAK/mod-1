package com.org.dos.support.admin.api;

import com.org.dos.support.admin.dto.AdminMemberResponse;
import com.org.dos.support.admin.dto.CreateMemberRequest;
import com.org.dos.support.admin.dto.CreateMemberResponse;
import com.org.dos.support.admin.dto.UpdateMemberRolesRequest;
import com.org.dos.support.admin.service.AdminUserService;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.auth.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Administrator user-management endpoints.
 * Traceability: FR-38, FR-41, NFR-17, §3.2
 */
@RestController
@RequestMapping("/api/v1/admin/users")
@Tag(name = "Admin User Management", description = "Administrative member onboarding, role management, and session revocation controls")
public class AdminUserController {

    private final AuthService authService;
    private final AdminUserService adminUserService;

    public AdminUserController(AuthService authService, AdminUserService adminUserService) {
        this.authService = authService;
        this.adminUserService = adminUserService;
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List or search organization members")
    public ResponseEntity<List<AdminMemberResponse>> listMembers(
            @RequestParam(required = false) String keyword) {
        return ResponseEntity.ok(adminUserService.listMembers(keyword));
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Create a new member account with assigned roles and one-time temporary password")
    public ResponseEntity<CreateMemberResponse> createMember(
            @Valid @RequestBody CreateMemberRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminUserService.createMember(request, principal));
    }

    @PutMapping("/{userId}/roles")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Update a member's roles and revoke active sessions")
    public ResponseEntity<AdminMemberResponse> updateMemberRoles(
            @PathVariable Long userId,
            @Valid @RequestBody UpdateMemberRolesRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(adminUserService.updateMemberRoles(userId, request, principal));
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
