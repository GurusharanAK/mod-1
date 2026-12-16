package com.org.dos.support.audit;

import com.org.dos.support.admin.model.SystemConfiguration;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.audit.dto.AuditVerificationResponse;
import com.org.dos.support.audit.model.AuditChainLock;
import com.org.dos.support.audit.model.AuditLog;
import com.org.dos.support.audit.repository.AuditChainLockRepository;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.audit.service.AuditHashChainService;
import com.org.dos.support.audit.service.AuditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Focused integration tests for Batch 5E: Audit Transaction Reliability.
 * Covers:
 * 1. A failure audit event persists after the surrounding business transaction rolls back.
 * 2. A successful business transaction and its audit event remain atomic.
 * 3. Concurrent audit writes preserve continuous hash-chain linkage.
 * 4. Independently committed failure events do not corrupt the chain.
 * 5. Existing audit hash verification (auditService.verifyChain()) still passes.
 *
 * Traceability: FR-26, NFR-06, F-14, F-5A2-03
 */
@SpringBootTest
@ActiveProfiles("test")
public class AuditTransactionReliabilityIntegrationTest {

    @Autowired
    private AuditService auditService;

    @Autowired
    private AuditLogRepository auditRepository;

    @Autowired
    private AuditChainLockRepository auditChainLockRepository;

    @Autowired
    private SystemConfigurationRepository configRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        auditRepository.deleteAll();
        resetChainLock();
    }

    @AfterEach
    void tearDown() {
        auditRepository.deleteAll();
        resetChainLock();
    }

    private void resetChainLock() {
        AuditChainLock lock = auditChainLockRepository.findById(1L).orElse(new AuditChainLock(1L));
        lock.setLastHash(AuditHashChainService.GENESIS_HASH);
        auditChainLockRepository.saveAndFlush(lock);
    }

    @Test
    @DisplayName("Scenario 1: A failure audit event persists after the surrounding business transaction rolls back")
    void testFailureAuditEventPersistsAfterBusinessTransactionRollback() {
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);

        String testConfigKey = "test.tx.fail.key";
        configRepository.deleteById(testConfigKey);

        // Execute a business transaction that modifies state, logs a failure event, and rolls back
        assertThrows(RuntimeException.class, () -> {
            txTemplate.execute(status -> {
                // 1. Business operation in progress
                configRepository.save(new SystemConfiguration(testConfigKey, "uncommitted_value", "STRING", "test", "tester"));

                // 2. Failure occurs: log failure audit event with REQUIRES_NEW
                auditService.logFailureEvent(
                        "TICKET",
                        "DOS-FAIL-101",
                        "TRANSITION_REJECTED",
                        "agent-1",
                        "USER",
                        "ROLE_SUPPORT_AGENT",
                        "{\"reason\":\"invalid_state_transition\",\"attemptedStatus\":\"CLOSED\"}"
                );

                // 3. Surrounding business transaction fails and rolls back
                throw new RuntimeException("Business transaction failed; rollback triggered");
            });
        });

        // Verify: Business entity was rolled back
        Optional<SystemConfiguration> rolledBackConfig = configRepository.findByConfigKey(testConfigKey);
        assertTrue(rolledBackConfig.isEmpty(), "Business entity modification must be rolled back");

        // Verify: Failure audit record SURVIVED rollback
        List<AuditLog> failedLogs = auditRepository.findByEntityTypeAndEntityId("TICKET", "DOS-FAIL-101", Pageable.unpaged()).getContent();
        assertEquals(1, failedLogs.size(), "Failure audit event must survive transaction rollback");

        AuditLog logEntry = failedLogs.get(0);
        assertEquals("TRANSITION_REJECTED", logEntry.getAction());
        assertEquals("agent-1", logEntry.getActorId());
        assertEquals(AuditHashChainService.GENESIS_HASH, logEntry.getPreviousHash());
        assertNotNull(logEntry.getCurrentHash());

        // Verify cryptographic hash chain remains valid
        AuditVerificationResponse verification = auditService.verifyChain();
        assertTrue(verification.isChainValid(), "Chain must be cryptographically valid with persisted failure event");
        assertEquals(1, verification.verifiedEntries());
    }

    @Test
    @DisplayName("Scenario 2: A successful business transaction and its audit event remain atomic (REQUIRED)")
    void testSuccessfulBusinessTransactionAndAuditEventRemainAtomic() {
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);

        String successKey = "test.atomic.success";
        String failedKey = "test.atomic.failed";
        configRepository.deleteById(successKey);
        configRepository.deleteById(failedKey);

        // Case A: Successful transaction commits both business entity and audit log
        txTemplate.execute(status -> {
            configRepository.save(new SystemConfiguration(successKey, "val_1", "STRING", "test", "admin"));
            auditService.logEvent("CONFIG", successKey, "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"val\":\"val_1\"}");
            return null;
        });

        assertTrue(configRepository.findByConfigKey(successKey).isPresent(), "Committed business entity must exist");
        assertEquals(1, auditRepository.findByEntityTypeAndEntityId("CONFIG", successKey, Pageable.unpaged()).getTotalElements(),
                "Committed audit entry must exist");

        // Case B: Failed transaction using logEvent (REQUIRED) rolls back BOTH business entity and audit log
        assertThrows(RuntimeException.class, () -> {
            txTemplate.execute(status -> {
                configRepository.save(new SystemConfiguration(failedKey, "val_bad", "STRING", "test", "admin"));
                auditService.logEvent("CONFIG", failedKey, "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"val\":\"val_bad\"}");
                throw new RuntimeException("Rollback business transaction");
            });
        });

        assertTrue(configRepository.findByConfigKey(failedKey).isEmpty(), "Rolled-back business entity must NOT exist");
        assertEquals(0, auditRepository.findByEntityTypeAndEntityId("CONFIG", failedKey, Pageable.unpaged()).getTotalElements(),
                "Rolled-back audit entry must NOT exist (atomic rollback preserved)");

        // Hash chain verification across committed entries
        AuditVerificationResponse verification = auditService.verifyChain();
        assertTrue(verification.isChainValid());
        assertEquals(1, verification.verifiedEntries());
    }

    @Test
    @DisplayName("Scenario 3: Concurrent audit writes preserve continuous hash-chain linkage")
    void testConcurrentAuditWritesPreserveContinuousHashChainLinkage() throws Exception {
        int threadCount = 10;
        int eventsPerThread = 6;
        int totalExpectedCommitted = threadCount * eventsPerThread;

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        List<Future<Integer>> futures = new ArrayList<>();
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);

        for (int t = 0; t < threadCount; t++) {
            final int threadId = t;
            futures.add(executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                int committed = 0;
                for (int i = 0; i < eventsPerThread; i++) {
                    final int step = i;
                    if (step % 2 == 0) {
                        // Success path: logged in REQUIRED business transaction
                        txTemplate.execute(status -> {
                            auditService.logEvent(
                                    "TICKET",
                                    "DOS-TX-" + threadId + "-" + step,
                                    "RESOLVED",
                                    "resolver-" + threadId,
                                    "USER",
                                    "ROLE_RESOLVER",
                                    "{\"step\":" + step + "}"
                            );
                            return null;
                        });
                        committed++;
                    } else {
                        // Failure path: business transaction rolls back, failure audit logged with REQUIRES_NEW
                        try {
                            txTemplate.execute(status -> {
                                auditService.logFailureEvent(
                                        "TICKET",
                                        "DOS-FAIL-" + threadId + "-" + step,
                                        "REJECTED",
                                        "agent-" + threadId,
                                        "USER",
                                        "ROLE_SUPPORT_AGENT",
                                        "{\"step\":" + step + "}"
                                );
                                throw new RuntimeException("Simulated business error");
                            });
                        } catch (RuntimeException ignored) {
                            // Expected rollback of outer transaction; failure audit was committed via REQUIRES_NEW
                            committed++;
                        }
                    }
                }
                return committed;
            }));
        }

        // Wait for all threads to complete
        for (Future<Integer> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        executor.shutdown();

        // Verify cryptographic chain
        AuditVerificationResponse verification = auditService.verifyChain();
        assertTrue(verification.isChainValid(), "Concurrent chain must be 100% valid: " + verification.message());
        assertNull(verification.brokenAtId());
        assertEquals(totalExpectedCommitted, verification.verifiedEntries());

        // Verify strict ascending linkage
        List<AuditLog> allEntries = auditRepository.findAllByOrderByIdAsc();
        assertEquals(totalExpectedCommitted, allEntries.size());

        for (int i = 1; i < allEntries.size(); i++) {
            AuditLog prev = allEntries.get(i - 1);
            AuditLog curr = allEntries.get(i);
            assertEquals(prev.getCurrentHash(), curr.getPreviousHash(),
                    "Hash linkage broken at ID " + curr.getId() + " - fork or gap detected");
        }
    }

    @Test
    @DisplayName("Scenario 4: Independently committed failure events do not corrupt the chain")
    void testIndependentlyCommittedFailureEventsDoNotCorruptChain() {
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);

        // 1. Success Tx 1: logs E1 via logEvent. Commits.
        AuditLog e1 = txTemplate.execute(status ->
                auditService.logEvent("TICKET", "T-1", "CREATE", "req-1", "USER", "ROLE_REQUESTER", "{\"title\":\"First\"}")
        );
        assertNotNull(e1);

        // 2. Failure Tx 2: logs E2_fail via logFailureEvent. Tx 2 rolls back.
        assertThrows(RuntimeException.class, () -> {
            txTemplate.execute(status -> {
                auditService.logFailureEvent("TICKET", "T-1", "REJECT", "agent-1", "USER", "ROLE_SUPPORT_AGENT", "{\"reason\":\"invalid\"}");
                throw new RuntimeException("Tx 2 business failure");
            });
        });

        // 3. Failure Tx 3: logs E3_fail via logSecurityEvent. Tx 3 rolls back.
        assertThrows(RuntimeException.class, () -> {
            txTemplate.execute(status -> {
                auditService.logSecurityEvent("AUTH", "user-bad", "LOGIN_FAILED", "user-bad", "USER", "ROLE_REQUESTER", "{\"attempts\":3}");
                throw new RuntimeException("Tx 3 security failure");
            });
        });

        // 4. Success Tx 4: logs E4 via logEvent. Commits.
        AuditLog e4 = txTemplate.execute(status ->
                auditService.logEvent("TICKET", "T-1", "CLOSE", "admin-1", "USER", "ROLE_ADMINISTRATOR", "{\"reason\":\"closed\"}")
        );
        assertNotNull(e4);

        // 5. Verify all 4 entries exist in sequential chain
        List<AuditLog> logs = auditRepository.findAllByOrderByIdAsc();
        assertEquals(4, logs.size(), "All 4 events (2 success + 2 failure/security) must be in chain");

        AuditLog l1 = logs.get(0);
        AuditLog l2 = logs.get(1);
        AuditLog l3 = logs.get(2);
        AuditLog l4 = logs.get(3);

        assertEquals(AuditHashChainService.GENESIS_HASH, l1.getPreviousHash());
        assertEquals(l1.getCurrentHash(), l2.getPreviousHash(), "E2_fail must link to E1");
        assertEquals(l2.getCurrentHash(), l3.getPreviousHash(), "E3_fail must link to E2_fail");
        assertEquals(l3.getCurrentHash(), l4.getPreviousHash(), "E4 must link to E3_fail");

        // Verify cryptographic integrity
        AuditVerificationResponse verification = auditService.verifyChain();
        assertTrue(verification.isChainValid(), "Chain must be cryptographically valid across mixed transactions");
        assertEquals(4, verification.verifiedEntries());
        assertNull(verification.brokenAtId());
    }

    @Test
    @DisplayName("Scenario 5: Existing audit hash verification (auditService.verifyChain()) still passes and detects tampering")
    void testAuditHashVerificationWithVerifyChain() {
        // A: Empty chain
        AuditVerificationResponse emptyVerification = auditService.verifyChain();
        assertTrue(emptyVerification.isChainValid());
        assertEquals(0, emptyVerification.verifiedEntries());

        // B: Normal sequence of events
        AuditLog normal = auditService.logEvent("CONFIG", "sla.default", "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"val\":\"4h\"}");
        AuditLog failed = auditService.logFailureEvent("AUTH", "unknown", "BAD_CREDENTIALS", "unknown", "ANONYMOUS", null, "{\"ip\":\"127.0.0.1\"}");

        AuditVerificationResponse validVerification = auditService.verifyChain();
        assertTrue(validVerification.isChainValid());
        assertEquals(2, validVerification.verifiedEntries());
        assertNull(validVerification.brokenAtId());

        // C: Tampering detection on an independently persisted failure event (out-of-band SQL bypasses @Immutable)
        jdbcTemplate.update(
                "UPDATE audit_log SET current_hash = ? WHERE id = ?",
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                failed.getId()
        );

        AuditVerificationResponse tamperedVerification = auditService.verifyChain();
        assertFalse(tamperedVerification.isChainValid(), "Tampering with failure event must be detected");
        assertEquals(failed.getId(), tamperedVerification.brokenAtId(), "Must pinpoint the tampered record ID");
    }
}

