package com.org.dos.support.response;

public record DepartmentResponse(
        Long id,
        String code,
        String name,
        String description,
        boolean isActive,
        String jiraProjectKey
) {
    public DepartmentResponse(Long id, String code, String name, String description, boolean isActive) {
        this(id, code, name, description, isActive, null);
    }
}
