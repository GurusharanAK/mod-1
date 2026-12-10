package com.org.dos.support.admin.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.Set;

/**
 * Request payload for creating a new member account via the Admin Console.
 */
public record CreateMemberRequest(
        @NotBlank(message = "Name is required")
        @Size(max = 150, message = "Name cannot exceed 150 characters")
        String name,

        @NotBlank(message = "Email is required")
        @Email(message = "Email must be a valid email address")
        @Size(max = 255, message = "Email cannot exceed 255 characters")
        String email,

        @NotEmpty(message = "At least one role must be assigned")
        Set<String> roles,

        @Size(max = 100, message = "Department cannot exceed 100 characters")
        String department
) {}
