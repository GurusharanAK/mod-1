package com.org.dos.support.enums;

/**
 * Standard system roles for Role-Based Access Control (RBAC).
 * Traceability: FR-41
 */
public enum Role {
    ROLE_REQUESTER,
    ROLE_SUPPORT_AGENT,
    ROLE_RESOLVER,
    ROLE_ADMINISTRATOR;

    public String getAuthority() {
        return name();
    }
}
