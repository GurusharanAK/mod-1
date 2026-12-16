package com.org.dos.support.integration.jira.api;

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
import java.util.Locale;
import java.util.Map;

/**
 * Inbound webhook handler for Jira issue status updates with signature check,
 * idempotent replay protection, and configurable conflict resolution.
 * Traceability: FR-22, §8, P1 §3.4
 */
@RestController
@RequestMapping("/api/v1/integrations/jira")
@Tag(name = "Jira Integrations", description = "Inbound Jira webhook receiver")
public class JiraWebhookController {

    private static final long REPLAY_WINDOW_SECONDS = 300L;

    private final IntegrationLinkRepository linkRepository;
    private final ProcessedWebhookEventRepository webhookEventRepository;
    private final IntegrationConflictResolver conflictResolver;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final String webhookSecret;

    @Autowired(required = false)
    private Environment environment;

    @Value("${dos.integrations.jira.mock-enabled:true}")
    private boolean mockEnabled = true;

    public JiraWebhookController(
            IntegrationLinkRepository linkRepository,
            ProcessedWebhookEventRepository webhookEventRepository,
            IntegrationConflictResolver conflictResolver,
            UserRepository userRepository,
            ObjectMapper objectMapper,
            @Value("${dos.integrations.jira.webhook.secret:}") String webhookSecret) {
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
                    "dos.integrations.jira.webhook.secret (JIRA_WEBHOOK_SECRET) must be configured when prod profile is active and live mode is enabled");
        }
    }

    @PostMapping("/webhook")
    @Transactional
    @Operation(summary = "Receive inbound Jira webhook event (FR-22)")
    public ResponseEntity<Map<String, Object>> receiveWebhook(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String sharedSecretHeader,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String hmacSignature256,
            @RequestHeader(value = "X-Hub-Signature", required = false) String hubSignature,
            @RequestHeader(value = "X-Timestamp", required = false) String xTimestamp,
            @RequestHeader(value = "X-Webhook-Timestamp", required = false) String xWebhookTimestamp,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody String rawBody) {

        verifyAuth(sharedSecretHeader, hmacSignature256, hubSignature, rawBody);

        String explicitHeaderTs = firstNonBlank(xTimestamp, xWebhookTimestamp);
        if (explicitHeaderTs != null) {
            validateTimestampFreshness(explicitHeaderTs);
        }

        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            String headerKey = "JIRA:" + idempotencyKey.trim();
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

        String issueKey = extractIssueKey(root);
        String externalStatusRaw = extractStatus(root);
        String eventType = extractEventType(root);
        Instant externalUpdatedAt = parseTimestamp(root);

        if (issueKey.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Missing Jira issueKey in webhook payload");
        }
        if (externalStatusRaw.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Missing Jira status in webhook payload");
        }

        String effectiveKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? "JIRA:" + idempotencyKey.trim()
                : deriveDeterministicKey(issueKey, eventType,
                        explicitHeaderTs != null ? explicitHeaderTs : explicitJsonTs, rawBody);

        if (webhookEventRepository.existsByIdempotencyKey(effectiveKey)) {
            return ResponseEntity.ok(Map.of("status", "duplicate_ignored", "idempotencyKey", effectiveKey));
        }

        IntegrationLink link = linkRepository.findBySystemTypeAndExternalKey("JIRA", issueKey)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND,
                        "No linked ticket for Jira key: " + issueKey));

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
                "Synced from Jira issue " + issueKey + " (" + externalStatusRaw + ")"
        );

        try {
            webhookEventRepository.save(new ProcessedWebhookEvent(effectiveKey, "JIRA"));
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

    private void verifyAuth(String sharedSecret, String hmacSignature256, String hubSignature, String rawBody) {
        if (webhookSecret.isBlank()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Jira webhook secret is not configured");
        }
        if (sharedSecret != null && MessageDigest.isEqual(
                webhookSecret.getBytes(StandardCharsets.UTF_8),
                sharedSecret.trim().getBytes(StandardCharsets.UTF_8))) {
            return;
        }
        String payload = rawBody != null ? rawBody : "";
        if (verifyHmacHeader(hmacSignature256, payload, false) || verifyHmacHeader(hubSignature, payload, true)) {
            return;
        }
        throw new BusinessException(ErrorCode.INVALID_SIGNATURE, "Invalid Jira webhook signature or secret");
    }

    private boolean verifyHmacHeader(String signatureHeader, String payload, boolean allowSha1) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        try {
            String trimmed = signatureHeader.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            String algorithm = "HmacSHA256";
            String cleanHex = lower;
            if (allowSha1 && lower.startsWith("sha1=")) {
                algorithm = "HmacSHA1";
                cleanHex = lower.substring(5);
            } else if (lower.startsWith("sha256=")) {
                cleanHex = lower.substring(7);
            }
            Mac mac = Mac.getInstance(algorithm);
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), algorithm));
            String expected = HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    cleanHex.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            return false;
        }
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
            return tryParseInstant(trimmed);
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

    private String extractEventType(JsonNode root) {
        String event = root.path("webhookEvent").asText("").trim();
        if (!event.isBlank()) {
            return event;
        }
        return root.path("issue_event_type_name").asText("").trim();
    }

    private String deriveDeterministicKey(String issueKey, String eventType, String deliveryTs, String rawBody) {
        String canonical = "JIRA|" + safe(issueKey) + "|" + safe(eventType) + "|" + safe(deliveryTs) + "|" + safe(rawBody);
        return "JIRA-" + sha256Hex(canonical);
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

    private String extractIssueKey(JsonNode root) {
        String direct = root.path("issueKey").asText("").trim();
        if (!direct.isBlank()) {
            return direct;
        }
        return root.path("issue").path("key").asText("").trim();
    }

    private String extractStatus(JsonNode root) {
        String direct = root.path("status").asText("").trim();
        if (!direct.isBlank()) {
            return direct;
        }
        String nested = root.path("issue").path("fields").path("status").path("name").asText("").trim();
        if (!nested.isBlank()) {
            return nested;
        }
        JsonNode items = root.path("changelog").path("items");
        if (items.isArray()) {
            for (JsonNode item : items) {
                if ("status".equalsIgnoreCase(item.path("field").asText("").trim())) {
                    String toStatus = item.path("toString").asText("").trim();
                    if (!toStatus.isBlank()) {
                        return toStatus;
                    }
                }
            }
        }
        return "";
    }

    private Instant parseTimestamp(JsonNode root) {
        JsonNode tsNode = root.get("timestamp");
        if (tsNode != null && !tsNode.isNull()) {
            if (tsNode.isNumber()) {
                return Instant.ofEpochMilli(tsNode.asLong());
            }
            Instant parsed = tryParseInstant(tsNode.asText(""));
            if (parsed != null) {
                return parsed;
            }
        }
        Instant updatedAt = tryParseInstant(root.path("updatedAt").asText(""));
        if (updatedAt != null) {
            return updatedAt;
        }
        Instant issueUpdated = tryParseInstant(root.path("issue").path("fields").path("updated").asText(""));
        return issueUpdated != null ? issueUpdated : Instant.now();
    }

    private Instant tryParseInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        try {
            return Instant.parse(trimmed);
        } catch (Exception ignored) {
            // Try ISO/Jira offset timestamps such as +0000 or +05:30
        }
        try {
            String normalizedOffset = trimmed.replaceFirst("([+-]\\d{2})(\\d{2})$", "$1:$2");
            return OffsetDateTime.parse(normalizedOffset, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
        } catch (Exception ignored) {
            return null;
        }
    }

    private TicketStatus mapExternalStatus(String raw) {
        if (raw == null || raw.isBlank()) return null;
        return switch (raw.trim().toUpperCase()) {
            case "IN PROGRESS", "IN_PROGRESS", "DOING" -> TicketStatus.IN_PROGRESS;
            case "DONE", "RESOLVED", "FIXED" -> TicketStatus.RESOLVED;
            case "CLOSED" -> TicketStatus.CLOSED;
            case "REOPENED" -> TicketStatus.REOPENED;
            default -> null;
        };
    }
}
