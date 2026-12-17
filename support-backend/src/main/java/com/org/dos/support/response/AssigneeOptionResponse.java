package com.org.dos.support.response;

public record AssigneeOptionResponse(
        Long id,
        String username,
        String fullName,
        String email,
        String employeeId,
        String department
) {}
