package com.org.dos.support.dto;

public record AssignmentDispatchResult(
        boolean success,
        String externalTrackingId,
        String message
) {}
