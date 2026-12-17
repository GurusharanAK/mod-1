package com.org.dos.support.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateDepartmentRequest(
        @NotBlank(message = "Department code is required")
        String code,
        @NotBlank(message = "Department name is required")
        String name,
        String description,
        @Size(max = 32, message = "Jira project key cannot exceed 32 characters")
        String jiraProjectKey
) {
    public CreateDepartmentRequest(String code, String name, String description) {
        this(code, name, description, null);
    }
}
