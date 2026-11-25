package com.org.dos.support.queue.repository;

import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Repository for durable job backup queue.
 * Supports atomic claiming, worker lease tracking, heartbeat renewal, and exponential backoff retries.
 * Traceability: NFR-16, F-5A2-01, F-5A2-02
 */
@Repository
public interface JobQueueBackupRepository extends JpaRepository<JobQueueBackup, Long> {

    Optional<JobQueueBackup> findByJobId(String jobId);

    List<JobQueueBackup> findByStatusAndQueueName(JobStatus status, String queueName);

    Page<JobQueueBackup> findByStatus(JobStatus status, Pageable pageable);

    /**
     * Atomically claims a job with worker lease ownership and lease expiration.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.status = :newStatus, j.lockedBy = :workerId, " +
           "j.leaseExpiresAt = :leaseExpiresAt, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId AND (" +
           "  j.status = :pendingStatus " +
           "  OR (j.status = :processingStatus AND (" +
           "       (j.leaseExpiresAt IS NOT NULL AND j.leaseExpiresAt < :now) " +
           "       OR (j.leaseExpiresAt IS NULL AND j.updatedAt < :stuckThreshold)" +
           "     ))" +
           ")")
    int claimJobWithLease(@Param("jobId") String jobId,
                          @Param("workerId") String workerId,
                          @Param("newStatus") JobStatus newStatus,
                          @Param("now") Instant now,
                          @Param("leaseExpiresAt") Instant leaseExpiresAt,
                          @Param("stuckThreshold") Instant stuckThreshold,
                          @Param("pendingStatus") JobStatus pendingStatus,
                          @Param("processingStatus") JobStatus processingStatus);

    /**
     * Renews the lease of an actively processing job by the owning worker.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.leaseExpiresAt = :newLeaseExpiresAt, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId " +
           "  AND j.status = :processingStatus " +
           "  AND j.lockedBy = :workerId " +
           "  AND (j.leaseExpiresAt IS NULL OR j.leaseExpiresAt >= :now)")
    int renewLease(@Param("jobId") String jobId,
                   @Param("workerId") String workerId,
                   @Param("now") Instant now,
                   @Param("newLeaseExpiresAt") Instant newLeaseExpiresAt,
                   @Param("processingStatus") JobStatus processingStatus);

    /**
     * Atomically marks a job as COMPLETED by its owning worker.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.status = :completedStatus, j.lockedBy = NULL, " +
           "j.leaseExpiresAt = NULL, j.errorMessage = NULL, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId " +
           "  AND j.status = :processingStatus " +
           "  AND j.lockedBy = :workerId")
    int completeJob(@Param("jobId") String jobId,
                    @Param("workerId") String workerId,
                    @Param("now") Instant now,
                    @Param("completedStatus") JobStatus completedStatus,
                    @Param("processingStatus") JobStatus processingStatus);

    /**
     * Records a retryable failure with updated retry count and next eligible retry timestamp.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.status = :newStatus, j.lockedBy = NULL, " +
           "j.leaseExpiresAt = NULL, j.errorMessage = :errorMessage, " +
           "j.retryCount = :retryCount, j.maxRetries = :maxRetries, j.nextRetryAt = :nextRetryAt, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId AND j.status = :processingStatus AND j.lockedBy = :workerId")
    int recordFailureWithRetry(@Param("jobId") String jobId,
                               @Param("workerId") String workerId,
                               @Param("newStatus") JobStatus newStatus,
                               @Param("errorMessage") String errorMessage,
                               @Param("retryCount") int retryCount,
                               @Param("maxRetries") int maxRetries,
                               @Param("nextRetryAt") Instant nextRetryAt,
                               @Param("now") Instant now,
                               @Param("processingStatus") JobStatus processingStatus);

    /**
     * Records a terminal failure transitioning the job to DEAD_LETTER status.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.status = :terminalStatus, j.lockedBy = NULL, " +
           "j.leaseExpiresAt = NULL, j.errorMessage = :errorMessage, " +
           "j.retryCount = :retryCount, j.nextRetryAt = NULL, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId AND j.status = :processingStatus AND j.lockedBy = :workerId")
    int recordTerminalFailure(@Param("jobId") String jobId,
                              @Param("workerId") String workerId,
                              @Param("terminalStatus") JobStatus terminalStatus,
                              @Param("errorMessage") String errorMessage,
                              @Param("retryCount") int retryCount,
                              @Param("now") Instant now,
                              @Param("processingStatus") JobStatus processingStatus);

    /**
     * Atomically claims an eligible FAILED job for retry.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.status = :processingStatus, j.lockedBy = :workerId, " +
           "j.leaseExpiresAt = :leaseExpiresAt, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId " +
           "  AND j.status = :failedStatus " +
           "  AND j.retryCount < j.maxRetries " +
           "  AND (j.nextRetryAt IS NULL OR j.nextRetryAt <= :now)")
    int claimFailedJobForRetry(@Param("jobId") String jobId,
                               @Param("workerId") String workerId,
                               @Param("now") Instant now,
                               @Param("leaseExpiresAt") Instant leaseExpiresAt,
                               @Param("processingStatus") JobStatus processingStatus,
                               @Param("failedStatus") JobStatus failedStatus);

    /**
     * Finds jobs that are eligible for recovery:
     * 1. PENDING jobs created before the pendingThreshold (allowing Redis consumers priority).
     * 2. PROCESSING jobs whose worker lease has expired (indicating worker crash or lost heartbeat).
     */
    @Query("SELECT j FROM JobQueueBackup j WHERE j.queueName = :queueName AND (" +
           "  (j.status = :pendingStatus AND j.createdAt < :pendingThreshold) " +
           "  OR (j.status = :processingStatus AND (" +
           "       (j.leaseExpiresAt IS NOT NULL AND j.leaseExpiresAt < :now) " +
           "       OR (j.leaseExpiresAt IS NULL AND j.updatedAt < :stuckThreshold)" +
           "     ))" +
           ") ORDER BY j.createdAt ASC")
    List<JobQueueBackup> findRecoverableJobs(@Param("queueName") String queueName,
                                            @Param("pendingStatus") JobStatus pendingStatus,
                                            @Param("pendingThreshold") Instant pendingThreshold,
                                            @Param("processingStatus") JobStatus processingStatus,
                                            @Param("stuckThreshold") Instant stuckThreshold,
                                            @Param("now") Instant now);

    /**
     * Finds FAILED jobs that are eligible for automated retry.
     */
    @Query("SELECT j FROM JobQueueBackup j WHERE j.queueName = :queueName " +
           "AND j.status = :failedStatus " +
           "AND j.retryCount < j.maxRetries " +
           "AND (j.nextRetryAt IS NULL OR j.nextRetryAt <= :now) " +
           "ORDER BY j.nextRetryAt ASC, j.createdAt ASC")
    List<JobQueueBackup> findEligibleFailedJobs(@Param("queueName") String queueName,
                                               @Param("failedStatus") JobStatus failedStatus,
                                               @Param("now") Instant now);

    /**
     * Backward-compatible claim query without explicit worker lease.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.status = :newStatus, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId AND (j.status = :pendingStatus " +
           "OR (j.status = :processingStatus AND j.updatedAt < :stuckThreshold))")
    int claimJobForProcessing(@Param("jobId") String jobId,
                              @Param("newStatus") JobStatus newStatus,
                              @Param("now") Instant now,
                              @Param("pendingStatus") JobStatus pendingStatus,
                              @Param("processingStatus") JobStatus processingStatus,
                              @Param("stuckThreshold") Instant stuckThreshold);

    /**
     * Backward-compatible recovery query.
     */
    default List<JobQueueBackup> findRecoverableJobs(String queueName,
                                                    JobStatus pendingStatus,
                                                    Instant pendingThreshold,
                                                    JobStatus processingStatus,
                                                    Instant stuckThreshold) {
        return findRecoverableJobs(queueName, pendingStatus, pendingThreshold, processingStatus, stuckThreshold, Instant.now());
    }

    /**
     * Resets a FAILED job back to PENDING for manual retry.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.status = :pendingStatus, j.errorMessage = NULL, " +
           "j.lockedBy = NULL, j.leaseExpiresAt = NULL, j.nextRetryAt = NULL, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId AND (j.status = :failedStatus OR j.status = :deadLetterStatus)")
    int resetFailedJob(@Param("jobId") String jobId,
                       @Param("now") Instant now,
                       @Param("pendingStatus") JobStatus pendingStatus,
                       @Param("failedStatus") JobStatus failedStatus,
                       @Param("deadLetterStatus") JobStatus deadLetterStatus);

    default int resetFailedJob(String jobId, Instant now, JobStatus pendingStatus, JobStatus failedStatus) {
        return resetFailedJob(jobId, now, pendingStatus, failedStatus, JobStatus.DEAD_LETTER);
    }

    /**
     * Directly updates the updatedAt timestamp bypassing @PreUpdate lifecycle hooks.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.updatedAt = :updatedAt WHERE j.jobId = :jobId")
    int updateJobTimestamp(@Param("jobId") String jobId, @Param("updatedAt") Instant updatedAt);

    /**
     * Directly updates leaseExpiresAt for test simulations.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.leaseExpiresAt = :leaseExpiresAt WHERE j.jobId = :jobId")
    int updateJobLeaseExpiration(@Param("jobId") String jobId, @Param("leaseExpiresAt") Instant leaseExpiresAt);
}
