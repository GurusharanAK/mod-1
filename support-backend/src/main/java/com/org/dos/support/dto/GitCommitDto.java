package com.org.dos.support.dto;

import java.time.Instant;

public record GitCommitDto(
        String commitHash,
        String message,
        String author,
        Instant committedAt
) {}
