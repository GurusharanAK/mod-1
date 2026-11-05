package com.org.dos.support.integration.ado.dto;

public record AdoWorkItemResponse(
        String externalId,
        String externalKey,
        String externalUrl,
        String syncStatus
) {}
