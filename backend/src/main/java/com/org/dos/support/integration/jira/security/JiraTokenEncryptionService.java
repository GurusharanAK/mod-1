package com.org.dos.support.integration.jira.security;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * AES-256-GCM encryption service for per-user Jira API tokens at rest.
 * Format: Base64(12-byte IV || ciphertext+16-byte GCM tag).
 */
@Service
public class JiraTokenEncryptionService {

    private static final Logger log = LoggerFactory.getLogger(JiraTokenEncryptionService.class);
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH_BYTES = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final String DEV_FALLBACK_SEED = "dos-module01-dev-only-jira-token-encryption-key-2026";

    private final SecureRandom secureRandom = new SecureRandom();
    private final String configuredKey;
    private final Environment environment;
    private SecretKey secretKey;

    @Autowired
    public JiraTokenEncryptionService(
            @Value("${dos.integrations.jira.token-encryption-key:}") String configuredKey,
            @Autowired(required = false) Environment environment) {
        this.configuredKey = configuredKey != null ? configuredKey.trim() : "";
        this.environment = environment;
        initKey();
    }

    @PostConstruct
    void initKey() {
        boolean isProd = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod");
        if (configuredKey.isBlank()) {
            if (isProd) {
                throw new IllegalStateException(
                        "JIRA_TOKEN_ENCRYPTION_KEY (dos.integrations.jira.token-encryption-key) must be configured in prod profile");
            }
            log.warn("JIRA_TOKEN_ENCRYPTION_KEY is not set; using deterministic dev-only fallback key for Jira token encryption.");
            this.secretKey = new SecretKeySpec(sha256(DEV_FALLBACK_SEED), "AES");
            return;
        }

        byte[] keyBytes = decodeOrDeriveKey(configuredKey, isProd);
        this.secretKey = new SecretKeySpec(keyBytes, "AES");
    }

    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) {
            throw new IllegalArgumentException("Plaintext token must not be blank");
        }
        try {
            byte[] iv = new byte[IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            ByteBuffer buffer = ByteBuffer.allocate(iv.length + ciphertext.length);
            buffer.put(iv);
            buffer.put(ciphertext);
            return Base64.getEncoder().encodeToString(buffer.array());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to encrypt Jira API token", ex);
        }
    }

    public String decrypt(String encryptedBase64) {
        if (encryptedBase64 == null || encryptedBase64.isBlank()) {
            throw new IllegalArgumentException("Encrypted token must not be blank");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(encryptedBase64.trim());
            if (combined.length <= IV_LENGTH_BYTES) {
                throw new IllegalStateException("Invalid encrypted Jira token payload");
            }
            byte[] iv = Arrays.copyOfRange(combined, 0, IV_LENGTH_BYTES);
            byte[] ciphertext = Arrays.copyOfRange(combined, IV_LENGTH_BYTES, combined.length);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] plaintext = cipher.doFinal(ciphertext);
            return new String(plaintext, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to decrypt Jira API token", ex);
        }
    }

    private byte[] decodeOrDeriveKey(String rawKey, boolean isProd) {
        try {
            byte[] decoded = Base64.getDecoder().decode(rawKey);
            if (decoded.length == 32) {
                return decoded;
            }
            if (isProd) {
                throw new IllegalStateException(
                        "JIRA_TOKEN_ENCRYPTION_KEY must decode to 32 bytes (256-bit Base64) in prod profile");
            }
        } catch (IllegalArgumentException ignored) {
            if (isProd) {
                throw new IllegalStateException(
                        "JIRA_TOKEN_ENCRYPTION_KEY must be valid 32-byte Base64 in prod profile");
            }
        }
        return sha256(rawKey);
    }

    private byte[] sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(input.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
