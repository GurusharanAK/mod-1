package com.org.dos.support.exception;

import com.org.dos.support.enums.ErrorCode;

/**
 * Retryable AI triage provider failure (e.g., HTTP 429 rate limit, 5xx upstream outage,
 * network I/O error, or timeout) that should trigger queue exponential backoff before
 * escalating to MANUAL_TRIAGE upon retry exhaustion (H-5).
 */
public class TransientTriageException extends BusinessException {

    public TransientTriageException(String message) {
        super(ErrorCode.AI_TRIAGE_FAILED, message);
    }

    public TransientTriageException(String message, Throwable cause) {
        super(ErrorCode.AI_TRIAGE_FAILED, message);
        if (cause != null) {
            initCause(cause);
        }
    }
}
