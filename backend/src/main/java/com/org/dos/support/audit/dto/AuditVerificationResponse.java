package com.org.dos.support.audit.dto;

public record AuditVerificationResponse(
        boolean isChainValid,
        int verifiedEntries,
        Long brokenAtId,
        String message
) {}
