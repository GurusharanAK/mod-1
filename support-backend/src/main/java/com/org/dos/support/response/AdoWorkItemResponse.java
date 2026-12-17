package com.org.dos.support.response;

public record AdoWorkItemResponse(
        String externalId,
        String externalKey,
        String externalUrl,
        String syncStatus
) {}
