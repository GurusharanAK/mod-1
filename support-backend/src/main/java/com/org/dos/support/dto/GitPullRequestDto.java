package com.org.dos.support.dto;

public record GitPullRequestDto(
        int prNumber,
        String title,
        String status,
        String prUrl
) {}
