package com.org.dos.support.admin.dto;

import jakarta.validation.constraints.Size;

public record UpdateDepartmentRequest(
        String name,
        String description,
        Boolean isActive,
        @Size(max = 32, message = "Jira project key cannot exceed 32 characters")
        String jiraProjectKey
) {
    public UpdateDepartmentRequest(String name, String description, Boolean isActive) {
        this(name, description, isActive, null);
    }
}
