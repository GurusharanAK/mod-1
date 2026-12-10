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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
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

    private final IntegrationLinkRepository linkRepository;
    private final ProcessedWebhookEventRepository webhookEventRepository;
    private final IntegrationConflictResolver conflictResolver;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final String webhookSecret;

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

    @PostMapping("/webhook")
    @Transactional
    @Operation(summary = "Receive inbound Jira webhook event (FR-22)")
    public ResponseEntity<Map<String, Object>> receiveWebhook(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String sharedSecretHeader,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String hmacSignature,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody String rawBody) {

        verifyAuth(sharedSecretHeader, hmacSignature, rawBody);

        if (idempotencyKey != null && !idempotencyKey.isBlank()
                && webhookEventRepository.existsByIdempotencyKey("JIRA:" + idempotencyKey)) {
            return ResponseEntity.ok(Map.of("status", "duplicate_ignored"));
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Invalid JSON payload");
        }

        String issueKey = extractIssueKey(root);
        String externalStatusRaw = extractStatus(root);
        Instant externalUpdatedAt = parseTimestamp(root);

        if (issueKey.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Missing Jira issueKey in webhook payload");
        }
        if (externalStatusRaw.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Missing Jira status in webhook payload");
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

        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            webhookEventRepository.save(new ProcessedWebhookEvent("JIRA:" + idempotencyKey, "JIRA"));
        }

        return ResponseEntity.ok(Map.of("status", "processed", "applied", applied, "ticketNumber", ticket.getTicketNumber()));
    }

    private void verifyAuth(String sharedSecret, String hmacSignature, String rawBody) {
        if (webhookSecret.isBlank()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Jira webhook secret is not configured");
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
        throw new BusinessException(ErrorCode.INVALID_SIGNATURE, "Invalid Jira webhook signature or secret");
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
