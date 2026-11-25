package com.org.dos.support.queue;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.queue.service.JobHeartbeat;
import com.org.dos.support.queue.service.JobQueueService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.model.TicketAiTriage;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.repository.TicketAiTriageRepository;
import com.org.dos.support.triage.service.TriageQueueWorker;
import com.org.dos.support.triage.service.TriageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
public class QueueReliabilityIntegrationTest {

    @Autowired
    private JobQueueService jobQueueService;

    @Autowired
    private JobQueueBackupRepository backupRepository;

    @Autowired
    private TriageQueueWorker triageQueueWorker;

    @Autowired
    private TriageService triageService;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private DepartmentRepository departmentRepository;

    @Autowired
    private TicketAiTriageRepository triageRepository;

    @Autowired
    private UserRepository userRepository;

    private User requester;

    @BeforeEach
    void setUp() {
        requester = userRepository.findByUsername("queue-requester").orElseGet(() ->
                userRepository.save(new User("queue-requester", "hash", "EMP-Q1", "Queue User", "queue@dos.local",
                        "Eng", "HQ", "Dev", "111", Set.of(Role.ROLE_REQUESTER))));

        if (departmentRepository.findByCodeIgnoreCase("IT_SUPPORT").isEmpty()) {
            departmentRepository.save(new Department("IT_SUPPORT", "IT Support", "Hardware & desktop"));
        }
    }

    @AfterEach
    void tearDown() {
        backupRepository.deleteAll();
    }

    @Test
    @DisplayName("1. Heartbeat renews active lease periodically (F-5A2-01)")
    void testHeartbeatRenewsActiveLease() throws Exception {
        String jobId = "job:lease:hb:" + UUID.randomUUID();
        String workerId = "worker-hb-1";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 11111L));

        boolean claimed = jobQueueService.claimJob(jobId, workerId, Duration.ofSeconds(2));
        assertTrue(claimed, "Worker must claim job");

        JobQueueBackup initial = backupRepository.findByJobId(jobId).orElseThrow();
        Instant initialExpiry = initial.getLeaseExpiresAt();
        assertNotNull(initialExpiry);

        // Start heartbeat with 150ms interval and 3s lease extension
        try (JobHeartbeat heartbeat = jobQueueService.startHeartbeat(jobId, workerId, Duration.ofMillis(150), Duration.ofSeconds(3))) {
            Thread.sleep(400);
            assertFalse(heartbeat.isLost(), "Heartbeat should not be lost");

            JobQueueBackup renewed = backupRepository.findByJobId(jobId).orElseThrow();
            Instant renewedExpiry = renewed.getLeaseExpiresAt();
            assertNotNull(renewedExpiry);
            assertTrue(renewedExpiry.isAfter(initialExpiry),
                    "Renewed lease expiry [" + renewedExpiry + "] must be after initial expiry [" + initialExpiry + "]");
        }
    }

    @Test
    @DisplayName("2. Second worker cannot claim job with a valid lease (F-5A2-01)")
    void testSecondWorkerCannotClaimJobWithValidLease() {
        String jobId = "job:lease:concurrent:" + UUID.randomUUID();
        String workerA = "worker-A";
        String workerB = "worker-B";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 22222L));

        boolean claimedA = jobQueueService.claimJob(jobId, workerA, Duration.ofSeconds(60));
        assertTrue(claimedA, "Worker A must successfully claim the job");

        boolean claimedB = jobQueueService.claimJob(jobId, workerB, Duration.ofSeconds(60));
        assertFalse(claimedB, "Worker B must NOT be able to claim while Worker A holds a valid lease");

        JobQueueBackup backup = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(workerA, backup.getLockedBy());
        assertEquals(JobStatus.PROCESSING, backup.getStatus());
    }

    @Test
    @DisplayName("3. Expired lease can be recovered by another worker (F-5A2-01)")
    void testExpiredLeaseCanBeRecovered() {
        String jobId = "job:lease:expired:" + UUID.randomUUID();
        String workerA = "worker-A";
        String workerB = "worker-B";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 33333L));

        boolean claimedA = jobQueueService.claimJob(jobId, workerA, Duration.ofSeconds(60));
        assertTrue(claimedA);

        // Manually simulate lease expiration in the past
        JobQueueBackup backup = backupRepository.findByJobId(jobId).orElseThrow();
        backup.setLeaseExpiresAt(Instant.now().minusSeconds(10));
        backup.setUpdatedAt(Instant.now().minusSeconds(10));
        backupRepository.save(backup);

        // Worker B attempts to claim the job with expired lease
        boolean claimedB = jobQueueService.claimJob(jobId, workerB, Duration.ofSeconds(60));
        assertTrue(claimedB, "Worker B must be able to claim the job because Worker A's lease expired");

        JobQueueBackup updatedBackup = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(workerB, updatedBackup.getLockedBy());
        assertEquals(JobStatus.PROCESSING, updatedBackup.getStatus());
    }

    @Test
    @DisplayName("4. Crashed worker job becomes recoverable by sweep after lease expiry (F-5A2-01)")
    void testCrashedWorkerJobBecomesRecoverable() {
        String jobId = "job:crash:recovery:" + UUID.randomUUID();
        String workerCrash = "worker-crash";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 44444L));

        boolean claimed = jobQueueService.claimJob(jobId, workerCrash, Duration.ofSeconds(2));
        assertTrue(claimed);

        // Simulate crash: worker terminates, heartbeat stops, lease expires
        JobQueueBackup backup = backupRepository.findByJobId(jobId).orElseThrow();
        backup.setLeaseExpiresAt(Instant.now().minusSeconds(5));
        backup.setUpdatedAt(Instant.now().minusSeconds(5));
        backupRepository.save(backup);

        Instant pendingThreshold = Instant.now().minusSeconds(15);
        Instant stuckThreshold = Instant.now().minusSeconds(60);
        List<JobQueueBackup> recoverable = jobQueueService.getRecoverableJobs(
                TriageQueueWorker.QUEUE_NAME, pendingThreshold, stuckThreshold, Instant.now());

        boolean found = recoverable.stream().anyMatch(j -> j.getJobId().equals(jobId));
        assertTrue(found, "Job with expired lease must be discovered by recovery sweep");
    }

    @Test
    @DisplayName("5. Job exceeding retry limit enters DEAD_LETTER state (F-5A2-02)")
    void testJobExceedingRetryLimitEntersDeadLetter() {
        String jobId = "job:retry:deadletter:" + UUID.randomUUID();
        String worker = "worker-retry";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 55555L));

        int maxRetries = 2;

        // Attempt 1: Claim and fail
        boolean claimed = jobQueueService.claimJob(jobId, worker, Duration.ofSeconds(60));
        assertTrue(claimed);
        jobQueueService.recordFailure(jobId, worker, "Transient network failure", true, maxRetries, Duration.ofSeconds(1), Duration.ofSeconds(10), 2.0);

        JobQueueBackup attempt1 = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.FAILED, attempt1.getStatus());
        assertEquals(1, attempt1.getRetryCount());

        // Attempt 2: Eligible retry
        attempt1.setNextRetryAt(Instant.now().minusSeconds(1));
        backupRepository.save(attempt1);

        boolean claimedRetry = jobQueueService.claimFailedJobForRetry(jobId, worker, Duration.ofSeconds(60));
        assertTrue(claimedRetry);

        // Attempt 2 fails -> nextRetryCount will be 2 >= maxRetries (2) -> DEAD_LETTER
        jobQueueService.recordFailure(jobId, worker, "Still failing after retries", true, maxRetries, Duration.ofSeconds(1), Duration.ofSeconds(10), 2.0);

        JobQueueBackup deadLetterJob = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.DEAD_LETTER, deadLetterJob.getStatus(), "Job must transition to DEAD_LETTER after max retries");
        assertTrue(deadLetterJob.getErrorMessage().contains("Exceeded max retries"));
        assertEquals(2, deadLetterJob.getRetryCount());
    }

    @Test
    @DisplayName("6. Permanent failure enters DEAD_LETTER immediately without retry (F-5A2-02)")
    void testPermanentFailureEntersDeadLetterImmediately() {
        String jobId = "job:terminal:deadletter:" + UUID.randomUUID();
        String worker = "worker-terminal";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 66666L));

        boolean claimed = jobQueueService.claimJob(jobId, worker, Duration.ofSeconds(60));
        assertTrue(claimed);

        // Record terminal failure directly (e.g. TICKET_NOT_FOUND)
        jobQueueService.recordTerminalFailure(jobId, worker, "TICKET_NOT_FOUND: Ticket 66666 does not exist");

        JobQueueBackup backup = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.DEAD_LETTER, backup.getStatus());
        assertTrue(backup.getErrorMessage().contains("Non-retryable failure"));

        // Verify it is NOT returned in eligible retry query
        List<JobQueueBackup> retries = jobQueueService.getEligibleRetryJobs(TriageQueueWorker.QUEUE_NAME, Instant.now().plusSeconds(3600));
        boolean inRetries = retries.stream().anyMatch(j -> j.getJobId().equals(jobId));
        assertFalse(inRetries, "DEAD_LETTER job must never be eligible for retry");
    }

    @Test
    @DisplayName("7. Exponential backoff delays retries with configured multiplier and max cap (F-5A2-02)")
    void testExponentialBackoffDelaysRetries() {
        String jobId = "job:backoff:" + UUID.randomUUID();
        String worker = "worker-backoff";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 77777L));

        Duration initialBackoff = Duration.ofSeconds(2);
        Duration maxBackoff = Duration.ofSeconds(10);
        double multiplier = 2.0;

        // Claim and fail attempt 1 (current retryCount = 0 -> delay = 2 * 2^0 = 2s)
        jobQueueService.claimJob(jobId, worker, Duration.ofSeconds(60));
        Instant t1 = Instant.now();
        jobQueueService.recordFailure(jobId, worker, "Err 1", true, 5, initialBackoff, maxBackoff, multiplier);

        JobQueueBackup b1 = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(1, b1.getRetryCount());
        long delay1 = Duration.between(t1, b1.getNextRetryAt()).toSeconds();
        assertTrue(delay1 >= 1 && delay1 <= 3, "Attempt 1 delay should be ~2s (was " + delay1 + "s)");

        // Simulate retry eligibility
        b1.setNextRetryAt(Instant.now().minusSeconds(1));
        backupRepository.save(b1);

        // Claim and fail attempt 2 (current retryCount = 1 -> delay = 2 * 2^1 = 4s)
        jobQueueService.claimFailedJobForRetry(jobId, worker, Duration.ofSeconds(60));
        Instant t2 = Instant.now();
        jobQueueService.recordFailure(jobId, worker, "Err 2", true, 5, initialBackoff, maxBackoff, multiplier);

        JobQueueBackup b2 = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(2, b2.getRetryCount());
        long delay2 = Duration.between(t2, b2.getNextRetryAt()).toSeconds();
        assertTrue(delay2 >= 3 && delay2 <= 5, "Attempt 2 delay should be ~4s (was " + delay2 + "s)");
    }

    @Test
    @DisplayName("8. Concurrent workers cannot claim the same retry (F-5A2-02)")
    void testConcurrentWorkersCannotClaimSameRetry() throws Exception {
        String jobId = "job:retry:concurrent:" + UUID.randomUUID();
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 88888L));

        // Initial claim and failure
        jobQueueService.claimJob(jobId, "worker-init", Duration.ofSeconds(60));
        jobQueueService.recordFailure(jobId, "worker-init", "Transient failure", true, 3, Duration.ofSeconds(1), Duration.ofSeconds(10), 2.0);

        // Make it eligible for retry
        JobQueueBackup backup = backupRepository.findByJobId(jobId).orElseThrow();
        backup.setNextRetryAt(Instant.now().minusSeconds(5));
        backupRepository.save(backup);

        int threads = 4;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CyclicBarrier barrier = new CyclicBarrier(threads);
        AtomicInteger successCount = new AtomicInteger(0);

        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final String workerId = "worker-race-" + i;
            futures.add(executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                boolean claimed = jobQueueService.claimFailedJobForRetry(jobId, workerId, Duration.ofSeconds(60));
                if (claimed) {
                    successCount.incrementAndGet();
                }
                return claimed;
            }));
        }

        for (Future<Boolean> f : futures) {
            f.get(5, TimeUnit.SECONDS);
        }
        executor.shutdown();

        assertEquals(1, successCount.get(), "Exactly one concurrent worker must claim the retry");
        JobQueueBackup claimedBackup = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.PROCESSING, claimedBackup.getStatus());
        assertTrue(claimedBackup.getLockedBy().startsWith("worker-race-"));
    }

    @Test
    @DisplayName("9. Retried job does not create duplicate triage results (Idempotency)")
    @Transactional
    void testRetriedJobDoesNotCreateDuplicateTriageResults() {
        Ticket ticket = new Ticket(
                "DOS-QUEUE-RETRY-01",
                "Retry Idempotency Test Ticket",
                "Ensure retrying a triage job cannot create duplicate triage records",
                TicketType.INCIDENT,
                requester,
                requester.getEmployeeId(),
                requester.getFullName(),
                requester.getEmail(),
                requester.getDepartment(),
                requester.getLocation(),
                requester.getManagerName()
        );
        ticket = ticketRepository.save(ticket);
        Long savedTicketId = ticket.getId();

        // Execution 1 (original)
        TicketAiTriage triage1 = triageService.processTicketTriage(savedTicketId);
        assertNotNull(triage1);

        // Execution 2 (simulated retry)
        TicketAiTriage triage2 = triageService.processTicketTriage(savedTicketId);
        assertNotNull(triage2);
        assertEquals(triage1.getId(), triage2.getId(), "Retried triage execution must return existing record");

        long count = triageRepository.findAll().stream()
                .filter(t -> t.getTicket().getId().equals(savedTicketId))
                .count();
        assertEquals(1, count, "Only one triage record must exist for the ticket");
    }

    @Test
    @DisplayName("10. Successful COMPLETED job is not retried or recovered")
    void testSuccessfulJobIsNotRetried() {
        String jobId = "job:completed:no-retry:" + UUID.randomUUID();
        String worker = "worker-done";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 99999L));

        boolean claimed = jobQueueService.claimJob(jobId, worker, Duration.ofSeconds(60));
        assertTrue(claimed);

        boolean completed = jobQueueService.completeJob(jobId, worker);
        assertTrue(completed);

        JobQueueBackup backup = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.COMPLETED, backup.getStatus());

        // Check recovery sweep doesn't pick it up
        Instant pendingThreshold = Instant.now().minusSeconds(15);
        Instant stuckThreshold = Instant.now().minusSeconds(60);
        List<JobQueueBackup> recoverable = jobQueueService.getRecoverableJobs(
                TriageQueueWorker.QUEUE_NAME, pendingThreshold, stuckThreshold, Instant.now());
        assertFalse(recoverable.stream().anyMatch(j -> j.getJobId().equals(jobId)));

        // Check retry sweep doesn't pick it up
        List<JobQueueBackup> retries = jobQueueService.getEligibleRetryJobs(
                TriageQueueWorker.QUEUE_NAME, Instant.now().plusSeconds(3600));
        assertFalse(retries.stream().anyMatch(j -> j.getJobId().equals(jobId)));

        // Another worker attempts to claim it -> false
        boolean reClaim = jobQueueService.claimJob(jobId, "worker-other", Duration.ofSeconds(60));
        assertFalse(reClaim);
    }

    @Test
    @DisplayName("F-08: Two consumers attempting to claim the same job - exactly one succeeds")
    void testTwoConsumersAttemptingToProcessSameJob() {
        String jobId = "job:race:consumer:" + UUID.randomUUID();
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 99999L));

        boolean claim1 = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));
        boolean claim2 = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));

        assertTrue(claim1, "First consumer must successfully claim the job");
        assertFalse(claim2, "Second consumer must be rejected as job is already claimed");

        jobQueueService.markJobStatus(jobId, JobStatus.COMPLETED, null);

        boolean claim3 = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));
        assertFalse(claim3, "Consumer must not claim an already COMPLETED job");

        JobQueueBackup backup = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.COMPLETED, backup.getStatus());
    }

    @Test
    @DisplayName("F-08: Concurrent race between Redis consumer and DB sweep - exactly one claims the job")
    void testRedisAndMysqlRecoveryClaimRace() throws Exception {
        String jobId = "job:race:concurrent:" + UUID.randomUUID();
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 88888L));

        int threadCount = 2;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        AtomicInteger successfulClaims = new AtomicInteger(0);

        Callable<Boolean> claimTask = () -> {
            barrier.await(5, TimeUnit.SECONDS);
            boolean claimed = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));
            if (claimed) {
                successfulClaims.incrementAndGet();
            }
            return claimed;
        };

        Future<Boolean> f1 = executor.submit(claimTask);
        Future<Boolean> f2 = executor.submit(claimTask);

        boolean r1 = f1.get();
        boolean r2 = f2.get();
        executor.shutdown();

        assertEquals(1, successfulClaims.get(), "Exactly one concurrent consumer should succeed in claiming");
        assertTrue(r1 ^ r2, "One claim must be true and the other false (XOR)");
    }

    @Test
    @DisplayName("11. Configured queue defaults: lease 60s, heartbeat 15s, max retries 3, backoff 5s-300s")
    void testConfiguredQueueDefaults() {
        assertEquals(60L, triageQueueWorker.getLeaseDurationSeconds(), "Lease duration default must be 60 seconds");
        assertEquals(15L, triageQueueWorker.getHeartbeatIntervalSeconds(), "Heartbeat interval default must be 15 seconds");
        assertEquals(3L, triageQueueWorker.getMaxRetries(), "Max retries default must be 3");
        assertEquals(5L, triageQueueWorker.getRetryInitialDelaySeconds(), "Initial backoff default must be 5 seconds");
        assertEquals(300L, triageQueueWorker.getRetryMaxDelaySeconds(), "Max backoff default must be 300 seconds");
        assertEquals(2.0, triageQueueWorker.getRetryBackoffMultiplier(), 0.001, "Backoff multiplier default must be 2.0");
    }

    @Test
    @DisplayName("12. Dual-write enters MySQL backup queue with PENDING status")
    void testDualWriteEntersMysqlBackupQueue() {
        String jobId = "job:dualwrite:" + UUID.randomUUID();
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 54321L), 3);

        JobQueueBackup backup = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.PENDING, backup.getStatus());
        assertEquals(TriageQueueWorker.QUEUE_NAME, backup.getQueueName());
        assertTrue(backup.getPayloadJson().contains("54321"));
        assertEquals(0, backup.getRetryCount());
        assertEquals(3, backup.getMaxRetries());
        assertNull(backup.getLockedBy());
        assertNull(backup.getLeaseExpiresAt());
    }

    @Test
    @DisplayName("13. Jobs are not retried before nextRetryAt timestamp")
    void testJobNotRetriedBeforeNextRetryAt() {
        String jobId = "job:notyet:" + UUID.randomUUID();
        String worker = "worker-notyet";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 12345L));

        jobQueueService.claimJob(jobId, worker, Duration.ofSeconds(60));
        // Record failure with initial backoff 30s
        jobQueueService.recordFailure(jobId, worker, "Temporary downtime", true, 3, Duration.ofSeconds(30), Duration.ofSeconds(300), 2.0);

        // Verify nextRetryAt is in future
        JobQueueBackup failedJob = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.FAILED, failedJob.getStatus());
        assertTrue(failedJob.getNextRetryAt().isAfter(Instant.now()));

        // Cannot claim before nextRetryAt
        boolean claimedEarly = jobQueueService.claimFailedJobForRetry(jobId, "worker-early", Duration.ofSeconds(60));
        assertFalse(claimedEarly, "Job must NOT be claimed before nextRetryAt has arrived");

        // Not in eligible retry list
        List<JobQueueBackup> eligible = jobQueueService.getEligibleRetryJobs(TriageQueueWorker.QUEUE_NAME, Instant.now());
        assertFalse(eligible.stream().anyMatch(j -> j.getJobId().equals(jobId)));

        // Advance simulated time past nextRetryAt
        failedJob.setNextRetryAt(Instant.now().minusSeconds(1));
        backupRepository.save(failedJob);

        // Now it must be claimable
        boolean claimedOnTime = jobQueueService.claimFailedJobForRetry(jobId, "worker-ontime", Duration.ofSeconds(60));
        assertTrue(claimedOnTime, "Job must be claimed once nextRetryAt has arrived");

        JobQueueBackup retryingJob = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.PROCESSING, retryingJob.getStatus());
        assertEquals("worker-ontime", retryingJob.getLockedBy());
    }

    @Test
    @DisplayName("14. Successfully retried job transitions to COMPLETED and clears locks")
    void testSuccessfullyRetriedJobCanBeCompleted() {
        String jobId = "job:retry-success:" + UUID.randomUUID();
        String worker = "worker-retry-succ";
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 67890L));

        // Initial claim and fail
        jobQueueService.claimJob(jobId, worker, Duration.ofSeconds(60));
        jobQueueService.recordFailure(jobId, worker, "Initial network drop", true, 3, Duration.ofSeconds(1), Duration.ofSeconds(60), 2.0);

        // Simulate retry eligibility
        JobQueueBackup failed = backupRepository.findByJobId(jobId).orElseThrow();
        failed.setNextRetryAt(Instant.now().minusSeconds(1));
        backupRepository.save(failed);

        // Claim for retry
        boolean claimed = jobQueueService.claimFailedJobForRetry(jobId, worker, Duration.ofSeconds(60));
        assertTrue(claimed);

        // Complete job after successful reprocessing
        boolean completed = jobQueueService.completeJob(jobId, worker);
        assertTrue(completed);

        JobQueueBackup completedJob = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.COMPLETED, completedJob.getStatus());
        assertNull(completedJob.getLockedBy(), "LockedBy must be cleared upon completion");
        assertNull(completedJob.getLeaseExpiresAt(), "LeaseExpiresAt must be cleared upon completion");
        assertNull(completedJob.getErrorMessage(), "ErrorMessage must be cleared upon completion");
    }
}
