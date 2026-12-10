package com.org.dos.support.admin.dto;

/**
 * Response returned once after creating a member, carrying the one-time temporary password.
 */
public record CreateMemberResponse(
        AdminMemberResponse member,
        String temporaryPassword
) {}
