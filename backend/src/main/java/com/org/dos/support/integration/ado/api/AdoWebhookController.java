package com.org.dos.support.integration.ado.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.model.IntegrationLink;
import com.org.dos.support.integration.model.ProcessedWebhookEvent;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import com.org.dos.support.integration.service.IntegrationConflictResolver;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;

/**
 * Inbound webhook handler for Azure DevOps Service Hook status updates with signature check,
 * idempotent replay protection, and configurable conflict resolution.
 * Traceability: FR-23, §8, P1 §3.4
 */
@RestController
@RequestMapping("/api/v1/integrations/ado")
@Tag(name = "Azure DevOps Integrations", description = "Inbound Azure DevOps webhook receiver")
public class AdoWebhookController {

    private static final long REPLAY_WINDOW_SECONDS = 300L;

    private final IntegrationLinkRepository linkRepository;
    private final ProcessedWebhookEventRepository webhookEventRepository;
    private final IntegrationConflictResolver conflictResolver;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final String webhookSecret;

    @Autowired(required = false)
    private Environment environment;

    @Value("${dos.integrations.ado.mock-enabled:true}")
    private boolean mockEnabled = true;

    public AdoWebhookController(
            IntegrationLinkRepository linkRepository,
            ProcessedWebhookEventRepository webhookEventRepository,
            IntegrationConflictResolver conflictResolver,
            UserRepository userRepository,
            ObjectMapper objectMapper,
            @Value("${dos.integrations.ado.webhook.secret:}") String webhookSecret) {
        this.linkRepository = linkRepository;
        this.webhookEventRepository = webhookEventRepository;
        this.conflictResolver = conflictResolver;
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
        this.webhookSecret = webhookSecret != null ? webhookSecret.trim() : "";
    }

    @PostConstruct
    void validateProductionConfiguration() {
        boolean isProd = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod");
        if (isProd && !mockEnabled && webhookSecret.isBlank()) {
            throw new IllegalStateException(
                    "dos.integrations.ado.webhook.secret (ADO_WEBHOOK_SECRET) must be configured when prod profile is active and live mode is enabled");
        }
    }

    @PostMapping("/webhook")
    @Transactional
    @Operation(summary = "Receive inbound Azure DevOps webhook event (FR-23)")
    public ResponseEntity<Map<String, Object>> receiveWebhook(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String sharedSecretHeader,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String hmacSignature,
            @RequestHeader(value = "X-Timestamp", required = false) String xTimestamp,
            @RequestHeader(value = "X-Webhook-Timestamp", required = false) String xWebhookTimestamp,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody String rawBody) {

        verifyAuth(sharedSecretHeader, hmacSignature, rawBody);

        String explicitHeaderTs = firstNonBlank(xTimestamp, xWebhookTimestamp);
        if (explicitHeaderTs != null) {
            validateTimestampFreshness(explicitHeaderTs);
        }

        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            String headerKey = "ADO:" + idempotencyKey.trim();
            if (webhookEventRepository.existsByIdempotencyKey(headerKey)) {
                return ResponseEntity.ok(Map.of("status", "duplicate_ignored", "idempotencyKey", headerKey));
            }
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Invalid JSON payload");
        }

        String explicitJsonTs = extractExplicitWebhookTimestamp(root);
        if (explicitHeaderTs == null && explicitJsonTs != null) {
            validateTimestampFreshness(explicitJsonTs);
        }

        // Support both flat { workItemId, state, updatedAt } and ADO Service Hook payload structures
        String workItemKey = root.path("workItemId").asText("").trim();
        if (workItemKey.isBlank()) {
            workItemKey = root.path("externalKey").asText("").trim();
        }
        if (workItemKey.isBlank()) {
            workItemKey = root.path("resource").path("id").asText("").trim();
        }
        if (workItemKey.isBlank()) {
            workItemKey = root.path("resource").path("workItemId").asText("").trim();
        }

        String externalStatusRaw = root.path("status").asText("").trim();
        if (externalStatusRaw.isBlank()) {
            externalStatusRaw = root.path("state").asText("").trim();
        }
        if (externalStatusRaw.isBlank()) {
            externalStatusRaw = root.path("resource").path("fields").path("System.State").asText("").trim();
        }

        String eventType = root.path("eventType").asText("").trim();
        Instant externalUpdatedAt = parseTimestamp(root);

        if (workItemKey.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Missing Azure DevOps workItemId in webhook payload");
        }

        final String resolvedKey = workItemKey;
        final String normalizedNumericId = normalizeNumericWorkItemId(resolvedKey);

        String effectiveKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? "ADO:" + idempotencyKey.trim()
                : deriveDeterministicKey(normalizedNumericId, resolvedKey, eventType,
                        explicitHeaderTs != null ? explicitHeaderTs : explicitJsonTs, rawBody);

        if (webhookEventRepository.existsByIdempotencyKey(effectiveKey)) {
            return ResponseEntity.ok(Map.of("status", "duplicate_ignored", "idempotencyKey", effectiveKey));
        }

        IntegrationLink link = (normalizedNumericId != null
                ? linkRepository.findBySystemTypeAndExternalId("AZURE_DEVOPS", normalizedNumericId)
                : Optional.<IntegrationLink>empty())
                .or(() -> linkRepository.findBySystemTypeAndExternalKey("AZURE_DEVOPS", resolvedKey))
                .or(() -> normalizedNumericId != null
                        ? linkRepository.findBySystemTypeAndExternalKey("AZURE_DEVOPS", "ADO-" + normalizedNumericId)
                        : Optional.empty())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "No linked ticket for Azure DevOps work item: " + resolvedKey));

        Ticket ticket = link.getTicket();
        TicketStatus mappedStatus = mapExternalStatus(externalStatusRaw);
        User systemActor = userRepository.findByUsername("admin")
                .orElseGet(() -> userRepository.findAll().stream().findFirst().orElse(ticket.getRequester()));

        boolean applied = conflictResolver.resolveAndApplyExternalStatus(
                link,
                ticket,
                mappedStatus,
                externalUpdatedAt,
                systemActor,
                "Synced from Azure DevOps work item " + resolvedKey + " (" + externalStatusRaw + ")"
        );

        try {
            webhookEventRepository.save(new ProcessedWebhookEvent(effectiveKey, "AZURE_DEVOPS"));
        } catch (DataIntegrityViolationException ex) {
            return ResponseEntity.ok(Map.of("status", "duplicate_ignored", "idempotencyKey", effectiveKey));
        }

        return ResponseEntity.ok(Map.of(
                "status", "processed",
                "applied", applied,
                "ticketNumber", ticket.getTicketNumber(),
                "idempotencyKey", effectiveKey
        ));
    }

    private void validateTimestampFreshness(String rawTimestamp) {
        Instant parsed = parseFlexibleTimestamp(rawTimestamp);
        if (parsed == null) {
            throw new BusinessException(ErrorCode.INVALID_SIGNATURE, "Malformed webhook timestamp header");
        }
        long driftSeconds = Math.abs(Duration.between(parsed, Instant.now()).getSeconds());
        if (driftSeconds > REPLAY_WINDOW_SECONDS) {
            throw new BusinessException(ErrorCode.WEBHOOK_REPLAY_DETECTED,
                    "Webhook timestamp is outside the allowed +/-" + REPLAY_WINDOW_SECONDS + "s replay window");
        }
    }

    private Instant parseFlexibleTimestamp(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            long numeric = Long.parseLong(trimmed);
            long millis = numeric < 100_000_000_000L ? numeric * 1000L : numeric;
            return Instant.ofEpochMilli(millis);
        } catch (NumberFormatException ignored) {
            try {
                return Instant.parse(trimmed);
            } catch (Exception ignored2) {
                try {
                    String normalizedOffset = trimmed.replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2");
                    return OffsetDateTime.parse(normalizedOffset, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
                } catch (Exception ignored3) {
                    return null;
                }
            }
        }
    }

    private String extractExplicitWebhookTimestamp(JsonNode root) {
        JsonNode node = root.get("webhookTimestamp");
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText("").trim();
        return text.isBlank() ? null : text;
    }

    private String deriveDeterministicKey(String normalizedId, String resolvedKey, String eventType, String deliveryTs, String rawBody) {
        String canonical = "ADO|" + safe(normalizedId) + "|" + safe(resolvedKey) + "|" + safe(eventType) + "|"
                + safe(deliveryTs) + "|" + safe(rawBody);
        return "ADO-" + sha256Hex(canonical);
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return null;
    }

    private String safe(String val) {
        return val != null ? val : "";
    }

    private Instant parseTimestamp(JsonNode root) {
        String ts = root.path("updatedAt").asText("");
        if (ts.isBlank()) {
            ts = root.path("resource").path("revisedDate").asText("");
        }
        if (!ts.isBlank()) {
            try {
                return Instant.parse(ts);
            } catch (Exception ignored) {
                // fall back to now
            }
        }
        return Instant.now();
    }

    private void verifyAuth(String sharedSecret, String hmacSignature, String rawBody) {
        if (webhookSecret.isBlank()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Azure DevOps webhook secret is not configured");
        }
        if (sharedSecret != null && MessageDigest.isEqual(
                webhookSecret.getBytes(StandardCharsets.UTF_8),
                sharedSecret.trim().getBytes(StandardCharsets.UTF_8))) {
            return;
        }
        if (hmacSignature != null && !hmacSignature.isBlank()) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                String expected = HexFormat.of().formatHex(
                        mac.doFinal((rawBody != null ? rawBody : "").getBytes(StandardCharsets.UTF_8)));
                String clean = hmacSignature.trim().replaceFirst("^sha256=", "").toLowerCase();
                if (MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), clean.getBytes(StandardCharsets.UTF_8))) {
                    return;
                }
            } catch (Exception ignored) {
                // fall through
            }
        }
        throw new BusinessException(ErrorCode.INVALID_SIGNATURE, "Invalid Azure DevOps webhook signature or secret");
    }

    private TicketStatus mapExternalStatus(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return switch (raw.trim().toUpperCase()) {
            case "ACTIVE", "IN PROGRESS", "IN_PROGRESS", "DOING", "COMMITTED" -> TicketStatus.IN_PROGRESS;
            case "RESOLVED", "DONE", "FIXED" -> TicketStatus.RESOLVED;
            case "CLOSED" -> TicketStatus.CLOSED;
            case "REMOVED", "REJECTED" -> TicketStatus.REJECTED;
            case "NEW", "REOPENED" -> TicketStatus.REOPENED;
            default -> null;
        };
    }

    private String normalizeNumericWorkItemId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("#")) {
            trimmed = trimmed.substring(1).trim();
        } else if (trimmed.toUpperCase().startsWith("ADO-")) {
            trimmed = trimmed.substring(4).trim();
        }
        return trimmed.chars().allMatch(Character::isDigit) && !trimmed.isEmpty() ? trimmed : null;
    }
}
