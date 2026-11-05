package com.org.dos.support.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Quick dev role login request payload for testing environments.
 * Traceability: FR-42
 */
public class DevLoginRequest {

    @NotBlank(message = "Role is required (REQUESTER, AGENT, RESOLVER, ADMIN)")
    private String role;

    public DevLoginRequest() {}

    public DevLoginRequest(String role) {
        this.role = role;
    }

    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
}
