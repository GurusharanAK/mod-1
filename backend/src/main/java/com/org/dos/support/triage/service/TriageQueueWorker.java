package com.org.dos.support.triage.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.queue.service.JobQueueService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Durable worker that consumes ticket triage jobs from Redis list and MySQL backup queue.
 * Guarantees zero lost triage requests (NFR-16), autonomous processing (NFR-04),
 * and zero duplicate triage executions under concurrent multi-node consumption.
 * Traceability: FR-05, FR-29, NFR-04, NFR-16
 */
@Component
public class TriageQueueWorker {

    private static final Logger log = LoggerFactory.getLogger(TriageQueueWorker.class);
    public static final String QUEUE_NAME = "queue:ticket:triage";

    private final TriageService triageService;
    private final JobQueueService jobQueueService;
    private final JobQueueBackupRepository backupRepository;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Value("${dos.triage.worker.pending-grace-seconds:15}")
    private long pendingGraceSeconds = 15;

    @Value("${dos.triage.worker.stuck-timeout-seconds:60}")
    private long stuckTimeoutSeconds = 60;

    public TriageQueueWorker(
            TriageService triageService,
            JobQueueService jobQueueService,
            JobQueueBackupRepository backupRepository,
            @Autowired(required = false) StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper) {
        this.triageService = triageService;
        this.jobQueueService = jobQueueService;
        this.backupRepository = backupRepository;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Consumes jobs from Redis queue (if Redis is active).
     * Atomically claims the job in MySQL before processing to prevent duplicate execution.
     */
    @Scheduled(fixedDelayString = "${dos.triage.worker.redis-poll-ms:1000}")
    public void pollRedisQueue() {
        if (redisTemplate == null) {
            return;
        }

        try {
            String rawJson = redisTemplate.opsForList().leftPop(QUEUE_NAME);
            if (rawJson != null && !rawJson.isBlank()) {
                String jobId = extractJobId(rawJson);
                if (jobId != null) {
                    boolean claimed = jobQueueService.claimJob(jobId, Duration.ofSeconds(stuckTimeoutSeconds));
                    if (!claimed) {
                        log.info("Redis consumer skipped job [{}] - already claimed or completed by another worker", jobId);
                        return;
                    }
                }

                try {
                    processJobPayload(rawJson);
                    if (jobId != null) {
                        jobQueueService.markJobStatus(jobId, JobStatus.COMPLETED, null);
                    }
                } catch (Exception e) {
                    log.error("Failed to process Redis triage job [{}]: {}", jobId, e.getMessage());
                    if (jobId != null) {
                        jobQueueService.markJobStatus(jobId, JobStatus.FAILED, e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            log.trace("Redis poll skipped or failed: {}", e.getMessage());
        }
    }

    /**
     * Backup queue sweep: processes recoverable jobs from MySQL table.
     * Guarantees all jobs are processed even without Redis or after crashes (NFR-16).
     * Uses atomic claiming and grace-period thresholds to prevent racing with Redis or other instances.
     */
    @Scheduled(fixedDelayString = "${dos.triage.worker.db-sweep-ms:2000}")
    public void sweepPendingJobs() {
        Instant now = Instant.now();
        // If Redis is active, grant Redis consumer a grace period before sweeping PENDING jobs.
        // If Redis is inactive, sweep immediately.
        Instant pendingThreshold = (redisTemplate != null)
                ? now.minus(Duration.ofSeconds(pendingGraceSeconds))
                : now;
        Instant stuckThreshold = now.minus(Duration.ofSeconds(stuckTimeoutSeconds));

        List<JobQueueBackup> recoverableJobs = jobQueueService.getRecoverableJobs(QUEUE_NAME, pendingThreshold, stuckThreshold);
        for (JobQueueBackup job : recoverableJobs) {
            boolean claimed = jobQueueService.claimJob(job.getJobId(), Duration.ofSeconds(stuckTimeoutSeconds));
            if (!claimed) {
                log.debug("Sweep skipped job [{}] - already claimed or completed", job.getJobId());
                continue;
            }

            try {
                processJobPayload(job.getPayloadJson());
                jobQueueService.markJobStatus(job.getJobId(), JobStatus.COMPLETED, null);
            } catch (Exception e) {
                log.error("Failed to process backup triage job [{}]: {}", job.getJobId(), e.getMessage());
                jobQueueService.markJobStatus(job.getJobId(), JobStatus.FAILED, e.getMessage());
            }
        }
    }

    public void processJobPayload(String payloadJson) {
        try {
            JsonNode node = objectMapper.readTree(payloadJson);
            long ticketId = node.path("ticketId").asLong();
            if (ticketId > 0) {
                log.info("Processing async AI triage for ticket ID: {}", ticketId);
                triageService.processTicketTriage(ticketId);
            }
        } catch (Exception e) {
            log.error("Error deserializing triage job payload: {}", payloadJson, e);
            throw new RuntimeException("Failed to process triage job payload", e);
        }
    }

    public void setPendingGraceSeconds(long pendingGraceSeconds) {
        this.pendingGraceSeconds = pendingGraceSeconds;
    }

    public void setStuckTimeoutSeconds(long stuckTimeoutSeconds) {
        this.stuckTimeoutSeconds = stuckTimeoutSeconds;
    }

    private String extractJobId(String rawJson) {
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            String jobId = node.path("jobId").asText(null);
            return (jobId != null && !jobId.isBlank()) ? jobId : null;
        } catch (Exception e) {
            return null;
        }
    }
}
