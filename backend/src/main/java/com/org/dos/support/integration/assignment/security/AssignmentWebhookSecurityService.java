package com.org.dos.support.integration.assignment.security;

import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Service responsible for securing inbound external assignment webhooks.
 * Enforces HMAC-SHA256 signature verification, strict timestamp tolerance,
 * constant-time comparison (mitigating timing attacks), and replay protection.
 * Traceability: FR-12, §8.1, F-05, SEC-03
 */
@Service
public class AssignmentWebhookSecurityService {

    private static final Logger log = LoggerFactory.getLogger(AssignmentWebhookSecurityService.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    public static final String KNOWN_DEV_WEBHOOK_SECRET = "dos-assignment-webhook-default-secret-2026";

    private final String webhookSecret;
    private final long timestampToleranceSeconds;
    private final boolean signatureVerificationEnabled;
    private final ProcessedWebhookEventRepository webhookEventRepository;
    private final AuditService auditService;

    public AssignmentWebhookSecurityService(
            @Value("${dos.integrations.assignment.webhook.secret:}") String webhookSecret,
            @Value("${dos.integrations.assignment.webhook.timestamp-tolerance-seconds:300}") long timestampToleranceSeconds,
            @Value("${dos.integrations.assignment.webhook.signature-verification-enabled:true}") boolean signatureVerificationEnabled,
            ProcessedWebhookEventRepository webhookEventRepository) {
        this(webhookSecret, timestampToleranceSeconds, signatureVerificationEnabled, webhookEventRepository, null, null);
    }

    public AssignmentWebhookSecurityService(
            String webhookSecret,
            long timestampToleranceSeconds,
            boolean signatureVerificationEnabled,
            ProcessedWebhookEventRepository webhookEventRepository,
            Environment environment) {
        this(webhookSecret, timestampToleranceSeconds, signatureVerificationEnabled, webhookEventRepository, environment, null);
    }

    @Autowired
    public AssignmentWebhookSecurityService(
            @Value("${dos.integrations.assignment.webhook.secret:}") String webhookSecret,
            @Value("${dos.integrations.assignment.webhook.timestamp-tolerance-seconds:300}") long timestampToleranceSeconds,
            @Value("${dos.integrations.assignment.webhook.signature-verification-enabled:true}") boolean signatureVerificationEnabled,
            ProcessedWebhookEventRepository webhookEventRepository,
            @Autowired(required = false) Environment environment,
            @Autowired(required = false) AuditService auditService) {

        boolean isProd = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod");
        if (isProd) {
            if (!signatureVerificationEnabled) {
                throw new IllegalStateException("Production startup failed: Webhook signature verification cannot be disabled in prod profile (SEC-03).");
            }
            if (webhookSecret == null || webhookSecret.trim().isBlank()) {
                throw new IllegalStateException("Production startup failed: 'dos.integrations.assignment.webhook.secret' or 'ASSIGNMENT_WEBHOOK_SECRET' must be configured (SEC-03).");
            }
            if (KNOWN_DEV_WEBHOOK_SECRET.equals(webhookSecret.trim())) {
                throw new IllegalStateException("Production startup failed: Webhook secret cannot use the default development/sample secret (SEC-03). Configure a unique ASSIGNMENT_WEBHOOK_SECRET.");
            }
        }

        this.webhookSecret = webhookSecret != null ? webhookSecret.trim() : "";
        this.timestampToleranceSeconds = timestampToleranceSeconds;
        this.signatureVerificationEnabled = signatureVerificationEnabled;
        this.webhookEventRepository = webhookEventRepository;
        this.auditService = auditService;
    }

    /**
     * Verifies the authenticity, freshness, and replay-safety of an inbound webhook.
     *
     * @param signatureHeader Raw signature header (e.g. X-Signature or sha256=...)
     * @param timestampHeader Raw timestamp header (e.g. epoch millis or seconds)
     * @param rawPayload      The raw JSON request body
     * @param idempotencyKey  Optional client-supplied idempotency key
     */
    public void verifyWebhook(String signatureHeader, String timestampHeader, String rawPayload, String idempotencyKey) {
        if (!signatureVerificationEnabled) {
            log.warn("Webhook signature verification is disabled by configuration");
            return;
        }

        if (webhookSecret == null || webhookSecret.isBlank()) {
            log.error("Assignment webhook verification rejected: webhook secret is not configured on server (SEC-03)");
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Webhook secret is not configured on server");
        }

        // 1. Signature presence validation
        if (signatureHeader == null || signatureHeader.isBlank()) {
            log.warn("Rejected webhook: missing signature header");
            throw new BusinessException(ErrorCode.INVALID_SIGNATURE, "Missing required webhook signature header");
        }

        // 2. Timestamp presence and format validation
        if (timestampHeader == null || timestampHeader.isBlank()) {
            log.warn("Rejected webhook: missing timestamp header");
            throw new BusinessException(ErrorCode.INVALID_SIGNATURE, "Missing required webhook timestamp header");
        }

        long timestampMillis;
        try {
            timestampMillis = Long.parseLong(timestampHeader.trim());
            // If passed as seconds (10 digits), convert to milliseconds
            if (timestampMillis < 100_000_000_000L) {
                timestampMillis *= 1000L;
            }
        } catch (NumberFormatException e) {
            log.warn("Rejected webhook: invalid timestamp format [{}]", timestampHeader);
            throw new BusinessException(ErrorCode.INVALID_SIGNATURE, "Malformed webhook timestamp header");
        }

        // 3. Timestamp drift / replay window validation
        long now = Instant.now().toEpochMilli();
        long toleranceMillis = timestampToleranceSeconds * 1000L;
        long timeDrift = Math.abs(now - timestampMillis);

        if (timeDrift > toleranceMillis) {
            log.warn("Rejected webhook: timestamp drift of {}ms exceeds allowed tolerance of {}ms (timestamp: {}, now: {})",
                    timeDrift, toleranceMillis, timestampMillis, now);
            recordSecurityAudit("WEBHOOK_REPLAY_REJECTED", java.util.Map.of("timeDriftMs", timeDrift));
            throw new BusinessException(ErrorCode.WEBHOOK_REPLAY_DETECTED,
                    "Webhook timestamp is outside tolerance window (" + timestampToleranceSeconds + "s)");
        }

        // 4. HMAC-SHA256 signature verification with constant-time comparison
        String expectedSignature = computeHmacSha256(timestampHeader.trim(), rawPayload != null ? rawPayload : "", webhookSecret);
        String cleanProvidedSignature = cleanSignature(signatureHeader);

        byte[] expectedBytes = expectedSignature.toLowerCase().getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = cleanProvidedSignature.toLowerCase().getBytes(StandardCharsets.UTF_8);

        // Constant-time comparison protects against side-channel timing attacks
        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            log.warn("Rejected webhook: HMAC-SHA256 signature mismatch");
            recordSecurityAudit("WEBHOOK_SIGNATURE_REJECTED", java.util.Map.of("idempotencyKey", idempotencyKey != null ? idempotencyKey : ""));
            throw new BusinessException(ErrorCode.INVALID_SIGNATURE, "Invalid webhook HMAC-SHA256 signature");
        }

        // 5. Replay Protection: Check if this exact signed request was already processed
        String effectiveTrackingKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? idempotencyKey
                : deriveIdempotencyKey(cleanProvidedSignature);

        if (webhookEventRepository.existsByIdempotencyKey(effectiveTrackingKey)) {
            log.info("Webhook replay/duplicate detected for key [{}] - will be acknowledged idempotently", effectiveTrackingKey);
        }
    }

    /**
     * Computes HMAC-SHA256 using configured webhookSecret.
     */
    public String computeHmacSha256(String timestamp, String rawBody) {
        return computeHmacSha256(timestamp, rawBody, this.webhookSecret);
    }

    /**
     * Computes the HMAC-SHA256 hex string over the canonical signature payload:
     * payload = timestamp + "." + rawBody
     */
    public String computeHmacSha256(String timestamp, String rawBody, String secret) {
        try {
            String canonicalData = timestamp + "." + (rawBody != null ? rawBody : "");
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            SecretKeySpec secretKeySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
            mac.init(secretKeySpec);
            byte[] rawHmac = mac.doFinal(canonicalData.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(rawHmac);
        } catch (Exception e) {
            log.error("Failed to compute HMAC-SHA256", e);
            throw new RuntimeException("HMAC computation failure", e);
        }
    }

    public String deriveIdempotencyKey(String signature) {
        String clean = cleanSignature(signature);
        return "SIG-" + (clean.length() > 32 ? clean.substring(0, 32) : clean);
    }

    private String cleanSignature(String signature) {
        if (signature == null) {
            return "";
        }
        String clean = signature.trim();
        if (clean.toLowerCase().startsWith("sha256=")) {
            clean = clean.substring(7);
        }
        return clean;
    }

    public String getWebhookSecret() {
        return webhookSecret;
    }

    private void recordSecurityAudit(String action, java.util.Map<String, ?> details) {
        if (auditService != null) {
            auditService.logSecurityEvent("WEBHOOK", "ASSIGNMENT_CALLBACK", action,
                    "EXTERNAL_WEBHOOK", "INTEGRATION", null, details);
        }
    }
}
