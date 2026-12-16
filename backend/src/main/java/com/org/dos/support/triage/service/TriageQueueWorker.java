package com.org.dos.support.triage.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.queue.service.JobHeartbeat;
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
import java.util.UUID;

/**
 * Durable worker that consumes ticket triage jobs from Redis list and MySQL backup queue.
 * Guarantees zero lost triage requests (NFR-16), autonomous processing (NFR-04),
 * worker lease ownership with heartbeat renewal (F-5A2-01), and exponential backoff retry (F-5A2-02).
 * Traceability: FR-05, FR-29, NFR-04, NFR-16, F-5A2-01, F-5A2-02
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
    private final String instanceId = UUID.randomUUID().toString().substring(0, 8);
    private final java.util.concurrent.atomic.AtomicLong lastRedisWarnAtMs = new java.util.concurrent.atomic.AtomicLong(0L);

    @Value("${dos.triage.worker.pending-grace-seconds:15}")
    private long pendingGraceSeconds = 15;

    @Value("${dos.triage.worker.stuck-timeout-seconds:60}")
    private long stuckTimeoutSeconds = 60;

    @Value("${dos.queue.lease-duration-seconds:60}")
    private long leaseDurationSeconds = 60;

    @Value("${dos.queue.heartbeat-interval-seconds:15}")
    private long heartbeatIntervalSeconds = 15;

    @Value("${dos.queue.max-retries:3}")
    private long maxRetries = 3;

    @Value("${dos.queue.retry-initial-delay-seconds:5}")
    private long retryInitialDelaySeconds = 5;

    @Value("${dos.queue.retry-max-delay-seconds:300}")
    private long retryMaxDelaySeconds = 300;

    @Value("${dos.queue.retry-backoff-multiplier:2.0}")
    private double retryBackoffMultiplier = 2.0;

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
     * Atomically claims the job with worker lease in MySQL before processing to prevent duplicate execution.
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
                if (jobId == null) {
                    processJobPayload(rawJson);
                    return;
                }

                String workerId = generateWorkerId();
                Duration leaseDuration = Duration.ofSeconds(leaseDurationSeconds);
                boolean claimed = jobQueueService.claimJob(jobId, workerId, leaseDuration);
                if (!claimed) {
                    log.info("Redis consumer skipped job [{}] - already claimed or completed by another worker", jobId);
                    return;
                }

                executeJobWithHeartbeat(jobId, workerId, rawJson, leaseDuration);
            }
        } catch (Exception e) {
            logRedisPollFailure(e);
        }
    }

    /**
     * Backup queue sweep: processes recoverable jobs from MySQL table.
     * 1. Reclaims PENDING and expired-lease PROCESSING jobs.
     * 2. Automatically reclaims eligible FAILED jobs whose backoff time has arrived (F-5A2-02).
     */
    @Scheduled(fixedDelayString = "${dos.triage.worker.db-sweep-ms:2000}")
    public void sweepPendingJobs() {
        Instant now = Instant.now();
        Instant pendingThreshold = (redisTemplate != null)
                ? now.minus(Duration.ofSeconds(pendingGraceSeconds))
                : now;
        Instant stuckThreshold = now.minus(Duration.ofSeconds(stuckTimeoutSeconds));
        Duration leaseDuration = Duration.ofSeconds(leaseDurationSeconds);

        // 1. Recover pending or expired-lease jobs
        List<JobQueueBackup> recoverableJobs = jobQueueService.getRecoverableJobs(QUEUE_NAME, pendingThreshold, stuckThreshold, now);
        for (JobQueueBackup job : recoverableJobs) {
            String workerId = generateWorkerId();
            boolean claimed = jobQueueService.claimJob(job.getJobId(), workerId, leaseDuration);
            if (!claimed) {
                log.debug("Sweep skipped job [{}] - already claimed or completed", job.getJobId());
                continue;
            }

            executeJobWithHeartbeat(job.getJobId(), workerId, job.getPayloadJson(), leaseDuration);
        }

        // 2. Recover eligible failed jobs ready for retry
        List<JobQueueBackup> retryJobs = jobQueueService.getEligibleRetryJobs(QUEUE_NAME, now);
        for (JobQueueBackup job : retryJobs) {
            String workerId = generateWorkerId();
            boolean claimed = jobQueueService.claimFailedJobForRetry(job.getJobId(), workerId, leaseDuration);
            if (!claimed) {
                log.debug("Retry sweep skipped job [{}] - already claimed by concurrent worker", job.getJobId());
                continue;
            }

            log.info("Worker [{}] retrying failed job [{}] (attempt {}/{})",
                    workerId, job.getJobId(), job.getRetryCount() + 1, job.getMaxRetries());
            executeJobWithHeartbeat(job.getJobId(), workerId, job.getPayloadJson(), leaseDuration);
        }
    }

    /**
     * Executes the job payload with active heartbeat lease renewal and error handling.
     */
    private void executeJobWithHeartbeat(String jobId, String workerId, String payloadJson, Duration leaseDuration) {
        Duration heartbeatInterval = Duration.ofSeconds(heartbeatIntervalSeconds);
        try (JobHeartbeat heartbeat = jobQueueService.startHeartbeat(jobId, workerId, heartbeatInterval, leaseDuration)) {
            processJobPayload(payloadJson);
            if (heartbeat.isLost()) {
                log.warn("Lease lost during processing of triage job [{}] by worker [{}]; skipping completion.", jobId, workerId);
                return;
            }
            boolean completed = jobQueueService.completeJob(jobId, workerId);
            if (!completed) {
                log.warn("Completion skipped for triage job [{}] by worker [{}] (lease expired or stolen).", jobId, workerId);
            }
        } catch (Exception e) {
            log.error("Failed to process triage job [{}]: {}", jobId, e.getMessage());
            boolean retryable = isRetryableException(e);
            JobStatus finalStatus = jobQueueService.recordFailureAndReturnStatus(
                    jobId,
                    workerId,
                    e.getMessage(),
                    retryable,
                    (int) maxRetries,
                    Duration.ofSeconds(retryInitialDelaySeconds),
                    Duration.ofSeconds(retryMaxDelaySeconds),
                    retryBackoffMultiplier
            );
            if (finalStatus == JobStatus.DEAD_LETTER) {
                long ticketId = extractTicketId(payloadJson);
                if (ticketId > 0) {
                    try {
                        triageService.routeToManualTriageAfterExhaustedRetries(ticketId, e.getMessage());
                    } catch (Exception manualEx) {
                        log.warn("Failed to route ticket [{}] to MANUAL_TRIAGE after DLQ: {}",
                                ticketId, manualEx.getMessage());
                    }
                }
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
            } else {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Missing or invalid ticketId in payload");
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            log.error("Error deserializing triage job payload: {}", e.getMessage());
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Failed to parse triage job payload");
        }
    }

    /**
     * Distinguishes retryable failures from permanent failures (F-5A2-02).
     */
    public static boolean isRetryableException(Throwable throwable) {
        if (throwable == null) {
            return true;
        }
        if (throwable instanceof BusinessException be) {
            if (be.getErrorCode() == ErrorCode.TICKET_NOT_FOUND
                    || be.getErrorCode() == ErrorCode.VALIDATION_FAILED) {
                return false;
            }
        }
        Throwable cause = throwable.getCause();
        if (cause != null && cause != throwable) {
            return isRetryableException(cause);
        }
        return true;
    }

    private String generateWorkerId() {
        return "worker-" + instanceId + "-" + Thread.currentThread().getId() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public void setPendingGraceSeconds(long pendingGraceSeconds) {
        this.pendingGraceSeconds = pendingGraceSeconds;
    }

    public void setStuckTimeoutSeconds(long stuckTimeoutSeconds) {
        this.stuckTimeoutSeconds = stuckTimeoutSeconds;
    }

    public void setLeaseDurationSeconds(long leaseDurationSeconds) {
        this.leaseDurationSeconds = leaseDurationSeconds;
    }

    public void setHeartbeatIntervalSeconds(long heartbeatIntervalSeconds) {
        this.heartbeatIntervalSeconds = heartbeatIntervalSeconds;
    }

    public void setMaxRetries(long maxRetries) {
        this.maxRetries = maxRetries;
    }

    public void setRetryInitialDelaySeconds(long retryInitialDelaySeconds) {
        this.retryInitialDelaySeconds = retryInitialDelaySeconds;
    }

    public void setRetryMaxDelaySeconds(long retryMaxDelaySeconds) {
        this.retryMaxDelaySeconds = retryMaxDelaySeconds;
    }

    public void setRetryBackoffMultiplier(double retryBackoffMultiplier) {
        this.retryBackoffMultiplier = retryBackoffMultiplier;
    }

    public long getLeaseDurationSeconds() {
        return leaseDurationSeconds;
    }

    public long getHeartbeatIntervalSeconds() {
        return heartbeatIntervalSeconds;
    }

    public long getMaxRetries() {
        return maxRetries;
    }

    public long getRetryInitialDelaySeconds() {
        return retryInitialDelaySeconds;
    }

    public long getRetryMaxDelaySeconds() {
        return retryMaxDelaySeconds;
    }

    public double getRetryBackoffMultiplier() {
        return retryBackoffMultiplier;
    }

    public long getPendingGraceSeconds() {
        return pendingGraceSeconds;
    }

    public long getStuckTimeoutSeconds() {
        return stuckTimeoutSeconds;
    }

    private void logRedisPollFailure(Exception e) {
        long nowMs = System.currentTimeMillis();
        long prev = lastRedisWarnAtMs.get();
        if (nowMs - prev >= 60_000L && lastRedisWarnAtMs.compareAndSet(prev, nowMs)) {
            log.warn("Redis triage queue poll failed; DB backup sweep will recover pending jobs: {}", e.getMessage());
        } else {
            log.debug("Redis triage poll skipped or failed: {}", e.getMessage());
        }
    }

    private long extractTicketId(String rawJson) {
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            return node.path("ticketId").asLong(-1L);
        } catch (Exception e) {
            return -1L;
        }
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
