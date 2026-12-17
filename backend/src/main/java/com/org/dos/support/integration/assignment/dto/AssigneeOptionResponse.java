package com.org.dos.support.integration.assignment.dto;

public record AssigneeOptionResponse(
        Long id,
        String username,
        String fullName,
        String email,
        String employeeId,
        String department
) {}
