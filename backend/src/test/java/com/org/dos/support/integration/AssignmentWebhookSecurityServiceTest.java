package com.org.dos.support.integration;

import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.integration.assignment.security.AssignmentWebhookSecurityService;
import com.org.dos.support.integration.repository.ProcessedWebhookEventRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
class AssignmentWebhookSecurityServiceTest {

    @Mock
    private ProcessedWebhookEventRepository webhookEventRepository;

    @Test
    @DisplayName("SEC-03: Production profile fails startup if webhook secret is missing or blank")
    void testProdProfileFailsStartupWhenSecretMissing() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        IllegalStateException ex1 = assertThrows(IllegalStateException.class, () ->
                new AssignmentWebhookSecurityService("", 300, true, webhookEventRepository, prodEnv));
        assertTrue(ex1.getMessage().contains("ASSIGNMENT_WEBHOOK_SECRET"));

        IllegalStateException ex2 = assertThrows(IllegalStateException.class, () ->
                new AssignmentWebhookSecurityService("   ", 300, true, webhookEventRepository, prodEnv));
        assertTrue(ex2.getMessage().contains("ASSIGNMENT_WEBHOOK_SECRET"));
    }

    @Test
    @DisplayName("SEC-03: Production profile fails startup if webhook secret matches default dev secret")
    void testProdProfileFailsStartupWhenDefaultSecretUsed() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        IllegalStateException ex = assertThrows(IllegalStateException.class, () ->
                new AssignmentWebhookSecurityService(
                        AssignmentWebhookSecurityService.KNOWN_DEV_WEBHOOK_SECRET,
                        300,
                        true,
                        webhookEventRepository,
                        prodEnv
                ));
        assertTrue(ex.getMessage().contains("cannot use the default development/sample secret"));
    }

    @Test
    @DisplayName("SEC-03: Production profile succeeds startup with unique custom secret")
    void testProdProfileSucceedsWithCustomSecret() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        assertDoesNotThrow(() ->
                new AssignmentWebhookSecurityService(
                        "my-super-secret-unique-production-webhook-key-2026",
                        300,
                        true,
                        webhookEventRepository,
                        prodEnv
                ));
    }

    @Test
    @DisplayName("SEC-03: verifyWebhook rejects request if secret is empty or blank")
    void testVerifyWebhookRejectsWhenSecretEmpty() {
        AssignmentWebhookSecurityService service = new AssignmentWebhookSecurityService(
                "",
                300,
                true,
                webhookEventRepository,
                new MockEnvironment()
        );

        assertThrows(BusinessException.class, () ->
                service.verifyWebhook("sig", String.valueOf(System.currentTimeMillis()), "{}", "key-1"));
    }
}

