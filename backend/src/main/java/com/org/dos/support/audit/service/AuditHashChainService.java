package com.org.dos.support.audit.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * Cryptographic SHA-256 hash chaining utility with deterministic canonical JSON serialization
 * and millisecond-truncated UTC timestamps so Java & MySQL 8 produce identical hashes on single INSERT.
 * Traceability: FR-26, NFR-06, §3.4
 */
@Service
public class AuditHashChainService {

    public static final String GENESIS_HASH =
            "0000000000000000000000000000000000000000000000000000000000000000";

    private static final ObjectMapper CANONICAL_MAPPER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    /**
     * Canonicalizes any raw JSON string or map/object into deterministic sorted-key JSON.
     */
    public String canonicalizeDetails(Object details) {
        if (details == null) {
            return "{}";
        }
        try {
            if (details instanceof String str) {
                String trimmed = str.trim();
                if (trimmed.isEmpty()) {
                    return "{}";
                }
                if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                    Object parsed = CANONICAL_MAPPER.readValue(trimmed, Object.class);
                    return CANONICAL_MAPPER.writeValueAsString(parsed);
                }
                return CANONICAL_MAPPER.writeValueAsString(Map.of("message", trimmed));
            }
            if (details instanceof Map<?, ?> map) {
                return CANONICAL_MAPPER.writeValueAsString(new TreeMap<>(map));
            }
            return CANONICAL_MAPPER.writeValueAsString(details);
        } catch (Exception ex) {
            return "{\"raw\":" + quoteSafe(String.valueOf(details)) + "}";
        }
    }

    private String quoteSafe(String raw) {
        try {
            return CANONICAL_MAPPER.writeValueAsString(raw);
        } catch (JsonProcessingException e) {
            return "\"unserializable\"";
        }
    }

    /**
     * Computes deterministic SHA-256 hash over immutable single-INSERT fields (excluding auto-increment ID).
     */
    public String computeEntryHash(
            String previousHash,
            String eventUuid,
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorType,
            String actorRole,
            String canonicalDetails,
            Instant createdAt) {
        String prev = previousHash != null ? previousHash : GENESIS_HASH;
        String ts = (createdAt != null ? createdAt : Instant.now())
                .truncatedTo(ChronoUnit.MILLIS)
                .toString();

        String payload = String.join("|",
                prev,
                nullSafe(eventUuid),
                nullSafe(entityType),
                nullSafe(entityId),
                nullSafe(action),
                nullSafe(actorId),
                nullSafe(actorType),
                nullSafe(actorRole),
                canonicalDetails != null ? canonicalDetails : "{}",
                ts
        );
        return sha256Hex(payload);
    }

    private String nullSafe(String s) {
        return s != null ? s : "";
    }

    public String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
