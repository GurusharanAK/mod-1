package com.org.dos.support.admin.dto;

import java.time.Instant;
import java.util.Set;

/**
 * Administrative view of a user account and its assigned RBAC roles.
 */
public record AdminMemberResponse(
        Long id,
        String username,
        String fullName,
        String email,
        String employeeId,
        String department,
        Set<String> roles,
        boolean active,
        boolean locked,
        Instant createdAt,
        boolean jiraConnected,
        String jiraEmail
) {
    public AdminMemberResponse(
            Long id,
            String username,
            String fullName,
            String email,
            String employeeId,
            String department,
            Set<String> roles,
            boolean active,
            boolean locked,
            Instant createdAt) {
        this(id, username, fullName, email, employeeId, department, roles, active, locked, createdAt, false, null);
    }
}
