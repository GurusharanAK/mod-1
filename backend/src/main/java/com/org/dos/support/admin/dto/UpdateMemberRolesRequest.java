package com.org.dos.support.admin.dto;

import jakarta.validation.constraints.NotEmpty;

import java.util.Set;

/**
 * Request payload for updating a member's assigned RBAC roles.
 */
public record UpdateMemberRolesRequest(
        @NotEmpty(message = "At least one role must be assigned")
        Set<String> roles
) {}
