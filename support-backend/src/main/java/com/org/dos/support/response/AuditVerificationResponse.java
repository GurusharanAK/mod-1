package com.org.dos.support.response;

public record AuditVerificationResponse(
        boolean isChainValid,
        int verifiedEntries,
        Long brokenAtId,
        String message
) {}
