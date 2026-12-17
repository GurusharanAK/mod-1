package com.org.dos.support.common.error;

import org.springframework.http.HttpStatus;

/**
 * Standard business error codes mapped to HTTP status codes.
 * Traceability: NFR-08
 */
public enum ErrorCode {
    // Auth & Security (FR-39, FR-40, FR-41, NFR-17)
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Invalid username or password"),
    ACCOUNT_LOCKED(HttpStatus.FORBIDDEN, "Account temporarily locked due to repeated failed attempts"),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "Token is invalid, expired, or malformed"),
    TOKEN_REVOKED(HttpStatus.UNAUTHORIZED, "Token has been revoked"),
    REFRESH_TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "Refresh token has expired"),
    REFRESH_TOKEN_REUSED(HttpStatus.UNAUTHORIZED, "Refresh token reuse detected; session revoked"),
    ACCESS_DENIED(HttpStatus.FORBIDDEN, "Access denied for current user role"),
    INVALID_SIGNATURE(HttpStatus.UNAUTHORIZED, "Invalid or missing webhook signature"),
    WEBHOOK_REPLAY_DETECTED(HttpStatus.UNAUTHORIZED, "Webhook timestamp expired or replay detected"),

    // Ticket & Validation (FR-01, FR-02, FR-27, NFR-14)
    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Field-level validation failed"),
    TICKET_NOT_FOUND(HttpStatus.NOT_FOUND, "Ticket not found"),
    ILLEGAL_STATE_TRANSITION(HttpStatus.BAD_REQUEST, "The requested status transition is not permitted"),
    CONCURRENT_MODIFICATION(HttpStatus.CONFLICT, "The ticket was updated by another user; please refresh and retry"),
    DATA_CONFLICT(HttpStatus.CONFLICT, "The requested operation conflicts with existing data"),

    // Attachments (FR-02, FR-27)
    ATTACHMENT_LIMIT_EXCEEDED(HttpStatus.BAD_REQUEST, "Maximum attachment count or size exceeded"),
    INVALID_FILE_TYPE(HttpStatus.BAD_REQUEST, "Unsupported file format. Only PNG, JPG, GIF, WEBP allowed"),
    ATTACHMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Attachment not found"),
    MALWARE_DETECTED(HttpStatus.BAD_REQUEST, "Malware detected in uploaded file"),
    MALWARE_SCAN_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "Malware scanner unavailable; upload rejected"),

    // AI & Integrations (FR-05, FR-22, FR-23)
    AI_TRIAGE_FAILED(HttpStatus.SERVICE_UNAVAILABLE, "AI triage analysis failed"),
    DEPARTMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Target resolver department not found"),
    INTEGRATION_UNAVAILABLE(HttpStatus.BAD_GATEWAY, "External engineering service temporarily unreachable"),
    JIRA_ACCOUNT_NOT_LINKED(HttpStatus.PRECONDITION_FAILED, "Jira account is not linked. Please link your Jira account first."),
    JIRA_CREDENTIALS_INVALID(HttpStatus.BAD_REQUEST, "Invalid Jira email or API token"),
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "User not found"),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "Requested resource not found"),

    // System
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected server error occurred");

    private final HttpStatus httpStatus;
    private final String defaultMessage;

    ErrorCode(HttpStatus httpStatus, String defaultMessage) {
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public HttpStatus getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
