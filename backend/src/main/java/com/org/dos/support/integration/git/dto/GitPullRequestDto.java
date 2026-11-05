package com.org.dos.support.integration.git.dto;

public record GitPullRequestDto(
        int prNumber,
        String title,
        String status,
        String prUrl
) {}
