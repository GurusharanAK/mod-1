package com.org.dos.support.integration.git.dto;

import java.time.Instant;

public record GitCommitDto(
        String commitHash,
        String message,
        String author,
        Instant committedAt
) {}
