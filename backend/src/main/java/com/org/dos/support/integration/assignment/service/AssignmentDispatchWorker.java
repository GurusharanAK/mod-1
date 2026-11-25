package com.org.dos.support.integration.assignment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.service.JobHeartbeat;
import com.org.dos.support.queue.service.JobQueueService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.triage.service.TriageService;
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
import java.util.concurrent.atomic.AtomicLong;

/**
 * Durable worker that consumes assignment dispatch jobs from Redis and MySQL backup queue
 * for tickets reaching ASSIGNMENT_PENDING after AI/manual classification.
 * Traceability: FR-11, NFR-04, NFR-16, P1 §3.2 / §3.4
 */
@Component
public class AssignmentDispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(AssignmentDispatchWorker.class);
    public static final String QUEUE_NAME = TriageService.ASSIGNMENT_QUEUE;

    private final AssignmentService assignmentService;
    private final TicketRepository ticketRepository;
    private final UserRepository userRepository;
    private final JobQueueService jobQueueService;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final String instanceId = UUID.randomUUID().toString().substring(0, 8);
    private final AtomicLong lastRedisWarnAtMs = new AtomicLong(0L);

    @Value("${dos.assignment.worker.pending-grace-seconds:15}")
    private long pendingGraceSeconds = 15;

    @Value("${dos.assignment.worker.stuck-timeout-seconds:60}")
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

    public AssignmentDispatchWorker(
            AssignmentService assignmentService,
            TicketRepository ticketRepository,
            UserRepository userRepository,
            JobQueueService jobQueueService,
            @Autowired(required = false) StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper) {
        this.assignmentService = assignmentService;
        this.ticketRepository = ticketRepository;
        this.userRepository = userRepository;
        this.jobQueueService = jobQueueService;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${dos.assignment.worker.redis-poll-ms:1000}")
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
                if (!jobQueueService.claimJob(jobId, workerId, leaseDuration)) {
                    log.debug("Redis consumer skipped assignment job [{}] - already claimed or completed", jobId);
                    return;
                }
                executeJobWithHeartbeat(jobId, workerId, rawJson, leaseDuration);
            }
        } catch (Exception e) {
            long now = System.currentTimeMillis();
            long prev = lastRedisWarnAtMs.get();
            if (now - prev >= 30_000L && lastRedisWarnAtMs.compareAndSet(prev, now)) {
                log.warn("Redis assignment queue poll failed (continuing with MySQL backup sweep): {}", e.getMessage());
            }
        }
    }

    @Scheduled(fixedDelayString = "${dos.assignment.worker.db-sweep-ms:2000}")
    public void sweepPendingJobs() {
        Instant now = Instant.now();
        Instant pendingThreshold = (redisTemplate != null)
                ? now.minus(Duration.ofSeconds(pendingGraceSeconds))
                : now;
        Instant stuckThreshold = now.minus(Duration.ofSeconds(stuckTimeoutSeconds));
        Duration leaseDuration = Duration.ofSeconds(leaseDurationSeconds);

        List<JobQueueBackup> recoverableJobs = jobQueueService.getRecoverableJobs(QUEUE_NAME, pendingThreshold, stuckThreshold, now);
        for (JobQueueBackup job : recoverableJobs) {
            String workerId = generateWorkerId();
            if (!jobQueueService.claimJob(job.getJobId(), workerId, leaseDuration)) {
                continue;
            }
            executeJobWithHeartbeat(job.getJobId(), workerId, job.getPayloadJson(), leaseDuration);
        }

        List<JobQueueBackup> retryJobs = jobQueueService.getEligibleRetryJobs(QUEUE_NAME, now);
        for (JobQueueBackup job : retryJobs) {
            String workerId = generateWorkerId();
            if (!jobQueueService.claimFailedJobForRetry(job.getJobId(), workerId, leaseDuration)) {
                continue;
            }
            executeJobWithHeartbeat(job.getJobId(), workerId, job.getPayloadJson(), leaseDuration);
        }
    }

    private void executeJobWithHeartbeat(String jobId, String workerId, String payloadJson, Duration leaseDuration) {
        Duration heartbeatInterval = Duration.ofSeconds(heartbeatIntervalSeconds);
        try (JobHeartbeat heartbeat = jobQueueService.startHeartbeat(jobId, workerId, heartbeatInterval, leaseDuration)) {
            processJobPayload(payloadJson);
            if (heartbeat.isLost()) {
                log.warn("Lease lost during assignment dispatch job [{}] by worker [{}]", jobId, workerId);
                return;
            }
            jobQueueService.completeJob(jobId, workerId);
        } catch (Exception e) {
            log.error("Failed assignment dispatch job [{}]: {}", jobId, e.getMessage());
            boolean retryable = !(e instanceof BusinessException be
                    && (be.getErrorCode() == ErrorCode.VALIDATION_FAILED
                    || be.getErrorCode() == ErrorCode.TICKET_NOT_FOUND
                    || be.getErrorCode() == ErrorCode.ILLEGAL_STATE_TRANSITION));
            jobQueueService.recordFailure(
                    jobId,
                    workerId,
                    e.getMessage(),
                    retryable,
                    (int) maxRetries,
                    Duration.ofSeconds(retryInitialDelaySeconds),
                    Duration.ofSeconds(retryMaxDelaySeconds),
                    retryBackoffMultiplier
            );
        }
    }

    public void processJobPayload(String payloadJson) {
        try {
            JsonNode node = objectMapper.readTree(payloadJson);
            long ticketId = node.path("ticketId").asLong();
            if (ticketId <= 0) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Missing or invalid ticketId in assignment job");
            }
            Ticket ticket = ticketRepository.findById(ticketId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));
            if (ticket.getStatus() != TicketStatus.ASSIGNMENT_PENDING && ticket.getStatus() != TicketStatus.CLASSIFIED) {
                log.debug("Skipping queued assignment dispatch for ticket [{}] in state [{}]",
                        ticket.getTicketNumber(), ticket.getStatus());
                return;
            }
            User systemActor = userRepository.findByUsername("admin")
                    .orElseGet(() -> userRepository.findAll().stream().findFirst().orElse(ticket.getRequester()));
            assignmentService.dispatchTicket(ticketId, systemActor);
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Invalid assignment job payload: " + e.getMessage());
        }
    }

    private String extractJobId(String rawJson) {
        try {
            JsonNode node = objectMapper.readTree(rawJson);
            return node.hasNonNull("jobId") ? node.get("jobId").asText() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String generateWorkerId() {
        return "assign-worker-" + instanceId + "-" + Thread.currentThread().threadId();
    }
}
