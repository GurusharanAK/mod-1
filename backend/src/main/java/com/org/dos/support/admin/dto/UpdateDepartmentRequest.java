package com.org.dos.support.admin.dto;

public record UpdateDepartmentRequest(
        String name,
        String description,
        Boolean isActive
) {}
