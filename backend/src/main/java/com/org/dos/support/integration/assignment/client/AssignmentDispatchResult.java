package com.org.dos.support.integration.assignment.client;

public record AssignmentDispatchResult(
        boolean success,
        String externalTrackingId,
        String message
) {}
