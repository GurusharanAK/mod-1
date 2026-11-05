package com.org.dos.support.queue;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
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
    @DisplayName("F-08: Two consumers attempting to claim the same job - exactly one succeeds")
    void testTwoConsumersAttemptingToProcessSameJob() {
        String jobId = "job:race:consumer:" + UUID.randomUUID();
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 99999L));

        // Consumer 1 claims the job
        boolean claim1 = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));
        // Consumer 2 attempts to claim the same job
        boolean claim2 = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));

        assertTrue(claim1, "First consumer must successfully claim the job");
        assertFalse(claim2, "Second consumer must be rejected as job is already claimed");

        // Consumer 1 completes processing
        jobQueueService.markJobStatus(jobId, JobStatus.COMPLETED, null);

        // Third consumer attempts to claim completed job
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
    @DisplayName("F-08: Worker failure recovery - stuck PROCESSING job is re-claimed after timeout")
    void testWorkerFailureAndSubsequentRecovery() {
        String jobId = "job:stuck:recovery:" + UUID.randomUUID();
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 77777L));

        // Worker claims job
        boolean claimed = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));
        assertTrue(claimed);

        // Worker crashes mid-execution. Simulate elapsed time exceeding stuck threshold
        JobQueueBackup stuckJob = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.PROCESSING, stuckJob.getStatus());
        jobQueueService.updateJobTimestamp(jobId, Instant.now().minusSeconds(120));

        // Recovery sweep checks for recoverable jobs with a 60-second stuck threshold
        Instant pendingThreshold = Instant.now().minusSeconds(15);
        Instant stuckThreshold = Instant.now().minusSeconds(60);
        List<JobQueueBackup> recoverable = jobQueueService.getRecoverableJobs(TriageQueueWorker.QUEUE_NAME, pendingThreshold, stuckThreshold);

        boolean foundStuckJob = recoverable.stream().anyMatch(j -> j.getJobId().equals(jobId));
        assertTrue(foundStuckJob, "Stuck job must be discovered by recovery query");

        // Recovery worker re-claims the stuck job
        boolean reClaimed = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));
        assertTrue(reClaimed, "Stuck job should be safely re-claimable after timeout");

        // Recovery worker finishes the job
        jobQueueService.markJobStatus(jobId, JobStatus.COMPLETED, null);

        JobQueueBackup completedJob = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.COMPLETED, completedJob.getStatus());
    }

    @Test
    @DisplayName("F-08: Failed job recovery - resets FAILED job to PENDING for safe retry")
    void testRecoverFailedJob() {
        String jobId = "job:failed:retry:" + UUID.randomUUID();
        jobQueueService.enqueue(TriageQueueWorker.QUEUE_NAME, jobId, Map.of("ticketId", 66666L));

        // Worker marks job as failed due to transient error
        jobQueueService.markJobStatus(jobId, JobStatus.FAILED, "Simulated transient AI API timeout");
        JobQueueBackup failedJob = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.FAILED, failedJob.getStatus());
        assertNotNull(failedJob.getErrorMessage());

        // Recover failed job
        boolean recovered = jobQueueService.recoverFailedJob(jobId);
        assertTrue(recovered, "Failed job must be safely recoverable");

        JobQueueBackup recoveredJob = backupRepository.findByJobId(jobId).orElseThrow();
        assertEquals(JobStatus.PENDING, recoveredJob.getStatus());
        assertNull(recoveredJob.getErrorMessage());

        // Now claimable again
        boolean reClaimed = jobQueueService.claimJob(jobId, Duration.ofSeconds(60));
        assertTrue(reClaimed);
    }

    @Test
    @DisplayName("F-08: TriageService ticket-level idempotency prevents duplicate triage executions")
    @Transactional
    void testTriageServiceIdempotency() {
        Ticket ticket = new Ticket(
                "DOS-QUEUE-IDEM-01",
                "Idempotency Test Ticket",
                "Ensure AI triage cannot run twice on the same ticket",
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

        final Long savedTicketId = ticket.getId();

        // First execution
        TicketAiTriage triage1 = triageService.processTicketTriage(savedTicketId);
        assertNotNull(triage1);
        Long triageId1 = triage1.getId();

        // Second execution on same ticket
        TicketAiTriage triage2 = triageService.processTicketTriage(savedTicketId);
        assertNotNull(triage2);
        assertEquals(triageId1, triage2.getId(), "Subsequent call must return the existing triage record");

        // Verify only 1 triage record exists in repository for this ticket
        long count = triageRepository.findAll().stream()
                .filter(t -> t.getTicket().getId().equals(savedTicketId))
                .count();
        assertEquals(1, count, "Only exactly one triage record must exist");
    }
}