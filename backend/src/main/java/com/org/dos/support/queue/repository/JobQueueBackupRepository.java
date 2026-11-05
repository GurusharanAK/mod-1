package com.org.dos.support.queue.repository;

import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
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
 * Supports atomic claiming, failure recovery, and stuck job sweeps across instances.
 * Traceability: NFR-16
 */
@Repository
public interface JobQueueBackupRepository extends JpaRepository<JobQueueBackup, Long> {

    Optional<JobQueueBackup> findByJobId(String jobId);

    List<JobQueueBackup> findByStatusAndQueueName(JobStatus status, String queueName);

    /**
     * Atomically claims a job if it is PENDING, or if it has been stuck in PROCESSING
     * longer than the specified threshold.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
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
     * Finds jobs that are eligible for recovery:
     * 1. PENDING jobs created before the pendingThreshold (allowing Redis consumers priority).
     * 2. PROCESSING jobs that have not been updated since stuckThreshold (indicating worker crash).
     */
    @Query("SELECT j FROM JobQueueBackup j WHERE j.queueName = :queueName AND " +
           "((j.status = :pendingStatus AND j.createdAt < :pendingThreshold) " +
           "OR (j.status = :processingStatus AND j.updatedAt < :stuckThreshold)) " +
           "ORDER BY j.createdAt ASC")
    List<JobQueueBackup> findRecoverableJobs(@Param("queueName") String queueName,
                                            @Param("pendingStatus") JobStatus pendingStatus,
                                            @Param("pendingThreshold") Instant pendingThreshold,
                                            @Param("processingStatus") JobStatus processingStatus,
                                            @Param("stuckThreshold") Instant stuckThreshold);

    /**
     * Resets a FAILED job back to PENDING for safe retry.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.status = :pendingStatus, j.errorMessage = NULL, j.updatedAt = :now " +
           "WHERE j.jobId = :jobId AND j.status = :failedStatus")
    int resetFailedJob(@Param("jobId") String jobId,
                       @Param("now") Instant now,
                       @Param("pendingStatus") JobStatus pendingStatus,
                       @Param("failedStatus") JobStatus failedStatus);

    /**
     * Directly updates the updatedAt timestamp bypassing @PreUpdate lifecycle hooks.
     * Useful for testing stuck job recovery simulations and maintenance operations.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE JobQueueBackup j SET j.updatedAt = :updatedAt WHERE j.jobId = :jobId")
    int updateJobTimestamp(@Param("jobId") String jobId, @Param("updatedAt") Instant updatedAt);
}
