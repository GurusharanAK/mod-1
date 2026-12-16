package com.org.dos.support.queue.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dual-write async job queue service.
 * Always writes a persistent record to MySQL 'job_queue_backup' (NFR-16),
 * then publishes to Redis for low-latency asynchronous processing (NFR-04).
 * Supports atomic job claiming, worker lease tracking, heartbeats, and
 * exponential backoff retry.
 * Traceability: NFR-04, NFR-16, F-5A2-01, F-5A2-02
 */
@Service
public class JobQueueService {

    private static final Logger log = LoggerFactory.getLogger(JobQueueService.class);

    private final JobQueueBackupRepository backupRepository;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ScheduledExecutorService heartbeatScheduler;
    private final TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private com.org.dos.support.common.metrics.SupportMetricsService metricsService;

    public JobQueueService(
            JobQueueBackupRepository backupRepository,
            @Autowired(required = false) StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager) {
        this.backupRepository = backupRepository;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.heartbeatScheduler = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "job-heartbeat-" + System.nanoTime());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    public void shutdown() {
        try {
            heartbeatScheduler.shutdownNow();
        } catch (Exception e) {
            log.warn("Error shutting down heartbeat scheduler: {}", e.getMessage());
        }
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void enqueue(String queueName, String jobId, Object payload) {
        enqueue(queueName, jobId, payload, 3);
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void enqueue(String queueName, String jobId, Object payload, int maxRetries) {
        String jsonPayload;
        try {
            jsonPayload = (payload instanceof String s) ? s : objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize queue job payload for job [{}]", jobId, e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to serialize job payload");
        }

        // 1. Persistent Dual-Write to MySQL (NFR-16: Zero Data Loss)
        JobQueueBackup backup = new JobQueueBackup(jobId, queueName, jsonPayload, maxRetries);
        backupRepository.save(backup);
        log.debug("Persisted durable backup for job [{}] in queue [{}]", jobId, queueName);

        // 2. Publish to Redis Queue AFTER DB commit so consumers never race uncommitted DB rows (§3.5)
        if (redisTemplate != null) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        pushToRedis(queueName, jobId, jsonPayload);
                    }
                });
            } else {
                pushToRedis(queueName, jobId, jsonPayload);
            }
        } else {
            log.debug("Redis not configured in current profile; job [{}] saved in MySQL backup queue", jobId);
        }
    }

    private void pushToRedis(String queueName, String jobId, String jsonPayload) {
        try {
            redisTemplate.opsForList().rightPush(queueName, jsonPayload);
            if (metricsService != null) metricsService.setRedisOutage(false);
            log.info("Pushed job [{}] to Redis queue [{}]", jobId, queueName);
        } catch (Exception e) {
            if (metricsService != null) metricsService.setRedisOutage(true);
            log.warn("Redis push failed for job [{}], MySQL backup is preserved for recovery: {}", jobId,
                    e.getMessage());
        }
    }

    /**
     * Atomically claims a job with worker lease ownership and lease expiration
     * (F-5A2-01).
     *
     * @param jobId         unique identifier of the job
     * @param workerId      unique identifier of the worker attempting to claim
     * @param leaseDuration duration for which this worker owns the lease
     * @return true if successfully claimed, false if already claimed with active
     *         lease or completed
     */
    @Transactional
    public boolean claimJob(String jobId, String workerId, Duration leaseDuration) {
        Instant now = Instant.now();
        Instant leaseExpiresAt = now.plus(leaseDuration);
        Instant stuckThreshold = now.minus(leaseDuration);
        int rowsUpdated = backupRepository.claimJobWithLease(
                jobId,
                workerId,
                JobStatus.PROCESSING,
                now,
                leaseExpiresAt,
                stuckThreshold,
                JobStatus.PENDING,
                JobStatus.PROCESSING);
        return rowsUpdated > 0;
    }

    /**
     * Backward-compatible claim method generating an ephemeral worker identifier.
     */
    @Transactional
    public boolean claimJob(String jobId, Duration stuckTimeout) {
        return claimJob(jobId, "worker:" + UUID.randomUUID(), stuckTimeout);
    }

    /**
     * Starts a periodic heartbeat timer extending the lease of an actively
     * processing job (F-5A2-01).
     *
     * @param jobId          unique identifier of the job
     * @param workerId       owning worker identifier
     * @param interval       interval between heartbeat executions
     * @param leaseExtension lease duration extension granted on each heartbeat
     * @return an AutoCloseable JobHeartbeat handle
     */
    public JobHeartbeat startHeartbeat(String jobId, String workerId, Duration interval, Duration leaseExtension) {
        AtomicBoolean lost = new AtomicBoolean(false);
        ScheduledFuture<?> future = heartbeatScheduler.scheduleWithFixedDelay(() -> {
            try {
                Boolean renewed = transactionTemplate.execute(status -> renewLease(jobId, workerId, leaseExtension));
                if (!Boolean.TRUE.equals(renewed)) {
                    lost.set(true);
                    log.warn(
                            "Heartbeat lease renewal failed for job [{}] owned by worker [{}] - lease expired, lost, or reclaimed",
                            jobId, workerId);
                } else {
                    log.debug("Heartbeat successfully renewed lease for job [{}] by worker [{}] (+{}s)",
                            jobId, workerId, leaseExtension.toSeconds());
                }
            } catch (Exception e) {
                log.warn("Heartbeat threw exception for job [{}] worker [{}]: {}", jobId, workerId, e.getMessage());
            }
        }, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);

        return new JobHeartbeat() {
            private final AtomicBoolean closed = new AtomicBoolean(false);

            @Override
            public void close() {
                if (closed.compareAndSet(false, true)) {
                    future.cancel(false);
                }
            }

            @Override
            public boolean isLost() {
                return lost.get();
            }
        };
    }

    /**
     * Renews the lease for an active job if and only if the requesting worker is
     * the current leaseholder.
     */
    @Transactional
    public boolean renewLease(String jobId, String workerId, Duration leaseExtension) {
        Instant now = Instant.now();
        Instant newLeaseExpiresAt = now.plus(leaseExtension);
        int rowsUpdated = backupRepository.renewLease(
                jobId,
                workerId,
                now,
                newLeaseExpiresAt,
                JobStatus.PROCESSING);
        return rowsUpdated > 0;
    }

    /**
     * Completes a processing job, ensuring only the current leaseholder can mark it
     * COMPLETED.
     */
    @Transactional
    public boolean completeJob(String jobId, String workerId) {
        int rowsUpdated = backupRepository.completeJob(
                jobId,
                workerId,
                Instant.now(),
                JobStatus.COMPLETED,
                JobStatus.PROCESSING);
        return rowsUpdated > 0;
    }

    /**
     * Records a failure for a job.
     * If retryable and retry count < maxRetries: schedules retry with exponential
     * backoff (F-5A2-02).
     * Otherwise: transitions job to terminal DEAD_LETTER status.
     */
    @Transactional
    public void recordFailure(String jobId, String workerId, String errorMessage, boolean retryable,
            int defaultMaxRetries, Duration initialBackoff, Duration maxBackoff, double backoffMultiplier) {
        recordFailureAndReturnStatus(jobId, workerId, errorMessage, retryable,
                defaultMaxRetries, initialBackoff, maxBackoff, backoffMultiplier);
    }

    @Transactional
    public JobStatus recordFailureAndReturnStatus(String jobId, String workerId, String errorMessage, boolean retryable,
            int defaultMaxRetries, Duration initialBackoff, Duration maxBackoff, double backoffMultiplier) {
        Optional<JobQueueBackup> optionalJob = backupRepository.findByJobId(jobId);
        if (optionalJob.isEmpty()) {
            return null;
        }
        JobQueueBackup job = optionalJob.get();

        int currentRetries = job.getRetryCount();
        int allowedMaxRetries = defaultMaxRetries > 0 ? defaultMaxRetries : (job.getMaxRetries() > 0 ? job.getMaxRetries() : 3);
        int nextRetryCount = currentRetries + 1;

        if (!retryable || nextRetryCount >= allowedMaxRetries) {
            String finalError = (!retryable)
                    ? "Non-retryable failure: " + errorMessage
                    : "Exceeded max retries (" + allowedMaxRetries + "): " + errorMessage;
            backupRepository.recordTerminalFailure(
                    jobId,
                    workerId,
                    JobStatus.DEAD_LETTER,
                    finalError,
                    nextRetryCount,
                    Instant.now(),
                    JobStatus.PROCESSING);
            log.warn("Job [{}] entered terminal DEAD_LETTER state (attempts: {}/{}): {}",
                    jobId, nextRetryCount, allowedMaxRetries, finalError);
            return JobStatus.DEAD_LETTER;
        } else {
            long delaySeconds = (long) (initialBackoff.toSeconds() * Math.pow(backoffMultiplier, currentRetries));
            if (delaySeconds > maxBackoff.toSeconds()) {
                delaySeconds = maxBackoff.toSeconds();
            }
            Instant nextRetryAt = Instant.now().plusSeconds(delaySeconds);

            backupRepository.recordFailureWithRetry(
                    jobId,
                    workerId,
                    JobStatus.FAILED,
                    errorMessage,
                    nextRetryCount,
                    allowedMaxRetries,
                    nextRetryAt,
                    Instant.now(),
                    JobStatus.PROCESSING);
            log.info("Job [{}] recorded as FAILED (attempt {}/{}). Next eligible retry scheduled at {} (+{}s): {}",
                    jobId, nextRetryCount, allowedMaxRetries, nextRetryAt, delaySeconds, errorMessage);
            return JobStatus.FAILED;
        }
    }

    /**
     * Convenience method to immediately record a terminal, non-retryable failure.
     */
    @Transactional
    public void recordTerminalFailure(String jobId, String workerId, String errorMessage) {
        recordFailure(jobId, workerId, errorMessage, false, 3, Duration.ofSeconds(1), Duration.ofSeconds(60), 2.0);
    }

    /**
     * Atomically claims an eligible FAILED job for retry.
     */
    @Transactional
    public boolean claimFailedJobForRetry(String jobId, String workerId, Duration leaseDuration) {
        Instant now = Instant.now();
        Instant leaseExpiresAt = now.plus(leaseDuration);
        int rowsUpdated = backupRepository.claimFailedJobForRetry(
                jobId,
                workerId,
                now,
                leaseExpiresAt,
                JobStatus.PROCESSING,
                JobStatus.FAILED);
        return rowsUpdated > 0;
    }

    /**
     * Retrieves FAILED jobs whose nextRetryAt timestamp has arrived.
     */
    @Transactional(readOnly = true)
    public List<JobQueueBackup> getEligibleRetryJobs(String queueName, Instant now) {
        return backupRepository.findEligibleFailedJobs(queueName, JobStatus.FAILED, now);
    }

    /**
     * Retrieves jobs eligible for recovery from the MySQL durable backup queue.
     */
    @Transactional(readOnly = true)
    public List<JobQueueBackup> getRecoverableJobs(String queueName, Instant pendingThreshold, Instant stuckThreshold,
            Instant now) {
        return backupRepository.findRecoverableJobs(
                queueName,
                JobStatus.PENDING,
                pendingThreshold,
                JobStatus.PROCESSING,
                stuckThreshold,
                now);
    }

    @Transactional(readOnly = true)
    public List<JobQueueBackup> getRecoverableJobs(String queueName, Instant pendingThreshold, Instant stuckThreshold) {
        return getRecoverableJobs(queueName, pendingThreshold, stuckThreshold, Instant.now());
    }

    /**
     * Resets a failed job to PENDING so that subsequent workers or recovery sweeps
     * can reprocess it.
     */
    @Transactional
    public boolean recoverFailedJob(String jobId) {
        int rowsUpdated = backupRepository.resetFailedJob(
                jobId,
                Instant.now(),
                JobStatus.PENDING,
                JobStatus.FAILED);
        return rowsUpdated > 0;
    }

    @Transactional
    public void markJobStatus(String jobId, JobStatus status, String errorMessage) {
        backupRepository.findByJobId(jobId).ifPresent(job -> {
            job.setStatus(status);
            job.setErrorMessage(errorMessage);
            job.setLockedBy(null);
            job.setLeaseExpiresAt(null);
            job.setUpdatedAt(Instant.now());
            backupRepository.save(job);
        });
    }

    @Transactional
    public void updateJobTimestamp(String jobId, Instant timestamp) {
        backupRepository.updateJobTimestamp(jobId, timestamp);
    }

    @Transactional
    public void updateJobLeaseExpiration(String jobId, Instant leaseExpiresAt) {
        backupRepository.updateJobLeaseExpiration(jobId, leaseExpiresAt);
    }

    @Transactional(readOnly = true)
    public Page<JobQueueBackup> getDeadLetterJobs(Pageable pageable) {
        return backupRepository.findByStatus(JobStatus.DEAD_LETTER, pageable);
    }

    @Transactional
    public JobQueueBackup replayDeadLetterJob(String jobId) {
        JobQueueBackup job = backupRepository.findByJobId(jobId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "Queue job not found: " + jobId));
        if (job.getStatus() != JobStatus.DEAD_LETTER && job.getStatus() != JobStatus.FAILED) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "Only FAILED or DEAD_LETTER jobs can be replayed (current: " + job.getStatus() + ")");
        }
        job.setStatus(JobStatus.PENDING);
        job.setRetryCount(0);
        job.setErrorMessage(null);
        job.setLockedBy(null);
        job.setLeaseExpiresAt(null);
        job.setNextRetryAt(null);
        job.setUpdatedAt(Instant.now());
        JobQueueBackup saved = backupRepository.save(job);

        if (redisTemplate != null) {
            final String q = saved.getQueueName();
            final String p = saved.getPayloadJson();
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        pushToRedis(q, saved.getJobId(), p);
                    }
                });
            } else {
                pushToRedis(q, saved.getJobId(), p);
            }
        }
        return saved;
    }
}
