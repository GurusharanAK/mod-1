package com.org.dos.support.admin.dto;

public record DepartmentResponse(
        Long id,
        String code,
        String name,
        String description,
        boolean isActive
) {}
