package com.org.dos.support.audit;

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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
public class AuditConcurrencyIntegrationTest {

    @Autowired
    private AuditService auditService;

    @Autowired
    private AuditLogRepository auditRepository;

    @Autowired
    private AuditChainLockRepository auditChainLockRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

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
    @DisplayName("F-14: Highly concurrent audit writes produce a valid, unbroken cryptographic hash chain without forks")
    void testConcurrentAuditWritesAndHashChainIntegrity() throws Exception {
        int threadCount = 10;
        int eventsPerThread = 5;
        int totalExpectedEvents = threadCount * eventsPerThread;

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        List<Future<List<AuditLog>>> futures = new ArrayList<>();

        for (int t = 0; t < threadCount; t++) {
            final int threadId = t;
            futures.add(executor.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                List<AuditLog> logged = new ArrayList<>();
                for (int i = 0; i < eventsPerThread; i++) {
                    AuditLog entry = auditService.logEvent(
                            "ORDER",
                            "ORD-" + threadId + "-" + i,
                            "UPDATE",
                            "user-" + threadId,
                            "USER",
                            "ROLE_SUPPORT_AGENT",
                            "{\"step\":" + i + "}"
                    );
                    logged.add(entry);
                }
                return logged;
            }));
        }

        // Wait for all threads to complete
        for (Future<List<AuditLog>> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        executor.shutdown();

        // 1. Verify chain integrity using the audit service cryptographic validator
        AuditVerificationResponse verification = auditService.verifyChainIntegrity();
        assertTrue(verification.isChainValid(), "Audit hash chain must remain 100% valid after concurrent appends: " + verification.message());
        assertNull(verification.brokenAtId(), "Chain must not have broken link ID");
        assertTrue(verification.verifiedEntries() >= totalExpectedEvents, "All entries must be cryptographically chained");

        // 2. Strict sequential check of all records in ascending ID order
        List<AuditLog> allEntries = auditRepository.findAllByOrderByIdAsc();
        assertTrue(allEntries.size() >= totalExpectedEvents);

        for (int i = 1; i < allEntries.size(); i++) {
            AuditLog prev = allEntries.get(i - 1);
            AuditLog curr = allEntries.get(i);
            assertEquals(prev.getCurrentHash(), curr.getPreviousHash(),
                    "Hash fork detected at ID " + curr.getId() + " - previousHash must strictly match prior record currentHash");
        }
    }

    @Test
    @DisplayName("F-14: Transaction rollback behavior - rolled back audit log does not corrupt subsequent chain")
    void testTransactionRollbackBehavior() {
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);

        // 1. Committed baseline entry
        AuditLog e1 = txTemplate.execute(status ->
                auditService.logEvent("CONFIG", "timeout", "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"val\":30}")
        );
        assertNotNull(e1);
        String e1Hash = e1.getCurrentHash();

        // 2. Transaction that writes an audit log but rolls back
        assertThrows(RuntimeException.class, () -> {
            txTemplate.execute(status -> {
                auditService.logEvent("CONFIG", "timeout", "UPDATE", "attacker", "USER", "ROLE_ADMINISTRATOR", "{\"val\":999}");
                throw new RuntimeException("Simulated business transaction failure requiring rollback");
            });
        });

        // 3. Subsequent committed entry
        AuditLog e2 = txTemplate.execute(status ->
                auditService.logEvent("CONFIG", "timeout", "UPDATE", "admin", "USER", "ROLE_ADMINISTRATOR", "{\"val\":60}")
        );
        assertNotNull(e2);

        // 4. Verify e2 links directly to e1, ignoring the rolled back transaction
        assertEquals(e1Hash, e2.getPreviousHash(), "Committed entry must link to last committed hash, not rolled back entry");

        // 5. Verify entire chain integrity
        AuditVerificationResponse verification = auditService.verifyChainIntegrity();
        assertTrue(verification.isChainValid(), "Chain must remain valid after transaction rollback");
        assertNull(verification.brokenAtId());
    }
}

