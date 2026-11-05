package com.org.dos.support.queue.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Dual-write async job queue service.
 * Always writes a persistent record to MySQL 'job_queue_backup' (NFR-16),
 * then publishes to Redis for low-latency asynchronous processing (NFR-04).
 * Supports atomic job claiming, failure recovery, and stuck job prevention.
 * Traceability: NFR-04, NFR-16
 */
@Service
public class JobQueueService {

    private static final Logger log = LoggerFactory.getLogger(JobQueueService.class);

    private final JobQueueBackupRepository backupRepository;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public JobQueueService(
            JobQueueBackupRepository backupRepository,
            @Autowired(required = false) StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper) {
        this.backupRepository = backupRepository;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void enqueue(String queueName, String jobId, Object payload) {
        String jsonPayload;
        try {
            jsonPayload = (payload instanceof String s) ? s : objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize queue job payload for job [{}]", jobId, e);
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "Failed to serialize job payload");
        }

        // 1. Persistent Dual-Write to MySQL (NFR-16: Zero Data Loss)
        JobQueueBackup backup = new JobQueueBackup(jobId, queueName, jsonPayload);
        backupRepository.save(backup);
        log.debug("Persisted durable backup for job [{}] in queue [{}]", jobId, queueName);

        // 2. Publish to Redis Queue (NFR-04: Sub-2s Acknowledgement)
        if (redisTemplate != null) {
            try {
                redisTemplate.opsForList().rightPush(queueName, jsonPayload);
                log.info("Pushed job [{}] to Redis queue [{}]", jobId, queueName);
            } catch (Exception e) {
                log.warn("Redis push failed for job [{}], MySQL backup is preserved for recovery: {}", jobId, e.getMessage());
            }
        } else {
            log.debug("Redis not configured in current profile; job [{}] saved in MySQL backup queue", jobId);
        }
    }

    /**
     * Atomically claims a job for processing, transitioning it to PROCESSING status.
     * Prevents race conditions between Redis consumers and database recovery sweeps.
     *
     * @param jobId unique identifier of the job
     * @param stuckTimeout duration after which a PROCESSING job is considered stuck and re-claimable
     * @return true if successfully claimed, false if already claimed or completed by another worker
     */
    @Transactional
    public boolean claimJob(String jobId, Duration stuckTimeout) {
        Instant now = Instant.now();
        Instant stuckThreshold = now.minus(stuckTimeout);
        int rowsUpdated = backupRepository.claimJobForProcessing(
                jobId,
                JobStatus.PROCESSING,
                now,
                JobStatus.PENDING,
                JobStatus.PROCESSING,
                stuckThreshold
        );
        return rowsUpdated > 0;
    }

    /**
     * Retrieves jobs eligible for recovery from the MySQL durable backup queue.
     */
    @Transactional(readOnly = true)
    public List<JobQueueBackup> getRecoverableJobs(String queueName, Instant pendingThreshold, Instant stuckThreshold) {
        return backupRepository.findRecoverableJobs(
                queueName,
                JobStatus.PENDING,
                pendingThreshold,
                JobStatus.PROCESSING,
                stuckThreshold
        );
    }

    /**
     * Resets a failed job to PENDING so that subsequent workers or recovery sweeps can reprocess it.
     */
    @Transactional
    public boolean recoverFailedJob(String jobId) {
        int rowsUpdated = backupRepository.resetFailedJob(
                jobId,
                Instant.now(),
                JobStatus.PENDING,
                JobStatus.FAILED
        );
        return rowsUpdated > 0;
    }

    @Transactional
    public void markJobStatus(String jobId, JobStatus status, String errorMessage) {
        backupRepository.findByJobId(jobId).ifPresent(job -> {
            job.setStatus(status);
            job.setErrorMessage(errorMessage);
            job.setUpdatedAt(Instant.now());
            backupRepository.save(job);
        });
    }

    @Transactional
    public void updateJobTimestamp(String jobId, Instant timestamp) {
        backupRepository.updateJobTimestamp(jobId, timestamp);
    }
}
