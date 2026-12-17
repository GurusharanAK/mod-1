package com.org.dos.support.integration.jira.security;

import com.org.dos.support.security.JiraTokenEncryptionService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class JiraTokenEncryptionServiceTest {

    @Test
    @DisplayName("AES-256-GCM encrypts/decrypts round-trip with unique IVs and detects tampering")
    void shouldEncryptDecryptWithUniqueIvAndDetectTampering() {
        byte[] rawKey = new byte[32];
        for (int i = 0; i < rawKey.length; i++) {
            rawKey[i] = (byte) (i + 1);
        }
        String base64Key = Base64.getEncoder().encodeToString(rawKey);
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        JiraTokenEncryptionService service = new JiraTokenEncryptionService(base64Key, prodEnv);

        String plaintext = "ATATT3xFfGF0-secret-jira-token-2026";
        String enc1 = service.encrypt(plaintext);
        String enc2 = service.encrypt(plaintext);

        assertNotEquals(plaintext, enc1);
        assertNotEquals(enc1, enc2, "Each encryption must use a fresh random 12-byte IV");
        assertEquals(plaintext, service.decrypt(enc1));
        assertEquals(plaintext, service.decrypt(enc2));

        // Tamper with ciphertext
        byte[] bytes = Base64.getDecoder().decode(enc1);
        bytes[bytes.length - 1] ^= 0x55;
        String tampered = Base64.getEncoder().encodeToString(bytes);
        assertThrows(IllegalStateException.class, () -> service.decrypt(tampered));
    }

    @Test
    @DisplayName("Prod profile fails fast when JIRA_TOKEN_ENCRYPTION_KEY is blank")
    void shouldFailFastInProdWhenKeyMissing() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        assertThrows(IllegalStateException.class, () -> new JiraTokenEncryptionService("", prodEnv));
    }
}
