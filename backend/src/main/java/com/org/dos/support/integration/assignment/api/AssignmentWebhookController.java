package com.org.dos.support.integration.assignment.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.assignment.dto.AssignmentCallbackRequest;
import com.org.dos.support.integration.assignment.security.AssignmentWebhookSecurityService;
import com.org.dos.support.integration.assignment.service.AssignmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Webhook receiver for inbound assignment results from the external Assignment System.
 * Enforces HMAC-SHA256 signature verification, replay protection, and idempotent event delivery.
 * Traceability: FR-12, §8.1, F-05
 */
@RestController
@RequestMapping("/api/v1/integrations/assignment")
@Tag(name = "Assignment Integrations", description = "Inbound webhook callback for external assignment orchestration")
public class AssignmentWebhookController {

    private final AssignmentService assignmentService;
    private final AssignmentWebhookSecurityService securityService;
    private final ObjectMapper objectMapper;

    public AssignmentWebhookController(
            AssignmentService assignmentService,
            AssignmentWebhookSecurityService securityService,
            ObjectMapper objectMapper) {
        this.assignmentService = assignmentService;
        this.securityService = securityService;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/callback")
    @Operation(summary = "Inbound assignment webhook callback", description = "Receives assignment decisions and transitions ticket to ASSIGNED with HMAC-SHA256 signature verification")
    public ResponseEntity<Map<String, Object>> handleAssignmentCallback(
            @RequestHeader(value = "X-Signature", required = false) String xSignature,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String xHubSignature,
            @RequestHeader(value = "X-Assignment-Signature", required = false) String xAssignmentSig,
            @RequestHeader(value = "X-Timestamp", required = false) String xTimestamp,
            @RequestHeader(value = "X-Signature-Timestamp", required = false) String xSigTimestamp,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-Idempotency-Key", required = false) String xIdempotencyKey,
            @RequestBody(required = false) String rawBody) {

        String signature = xSignature != null ? xSignature : (xHubSignature != null ? xHubSignature : xAssignmentSig);
        String timestamp = xTimestamp != null ? xTimestamp : xSigTimestamp;
        String key = idempotencyKey != null ? idempotencyKey : xIdempotencyKey;

        // Enforce HMAC-SHA256 signature verification, timestamp tolerance, and replay validation
        securityService.verifyWebhook(signature, timestamp, rawBody, key);

        if (rawBody == null || rawBody.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Request body cannot be empty");
        }

        AssignmentCallbackRequest request;
        try {
            request = objectMapper.readValue(rawBody, AssignmentCallbackRequest.class);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Malformed assignment callback JSON payload");
        }

        if (request == null || request.ticketNumber() == null || request.ticketNumber().isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "ticketNumber is required in callback payload");
        }

        String effectiveKey = (key != null && !key.isBlank()) ? key : securityService.deriveIdempotencyKey(signature);
        assignmentService.handleAssignmentCallback(request, effectiveKey);

        return ResponseEntity.ok(Map.of(
                "status", "ACKNOWLEDGED",
                "ticketNumber", request.ticketNumber()
        ));
    }
}
