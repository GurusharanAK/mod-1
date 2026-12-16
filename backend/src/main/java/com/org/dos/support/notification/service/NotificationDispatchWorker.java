package com.org.dos.support.notification.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.notification.model.NotificationDelivery;
import com.org.dos.support.queue.model.JobQueueBackup;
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
import java.util.concurrent.atomic.AtomicLong;

/**
 * Durable async worker consuming queued notification dispatch jobs from Redis and
 * MySQL backup queue (`queue:notification:dispatch`) outside caller DB transactions.
 * Traceability: FR-25, NFR-04, NFR-16, C-08
 */
@Component
public class NotificationDispatchWorker {

    private static final Logger log = LoggerFactory.getLogger(NotificationDispatchWorker.class);
    public static final String QUEUE_NAME = NotificationService.NOTIFICATION_QUEUE;

    private final NotificationService notificationService;
    private final JobQueueService jobQueueService;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final String instanceId = UUID.randomUUID().toString().substring(0, 8);
    private final AtomicLong lastRedisWarnAtMs = new AtomicLong(0L);

    @Value("${dos.notification.worker.pending-grace-seconds:15}")
    private long pendingGraceSeconds = 15;

    @Value("${dos.notification.worker.stuck-timeout-seconds:60}")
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

    public NotificationDispatchWorker(
            NotificationService notificationService,
            JobQueueService jobQueueService,
            @Autowired(required = false) StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper) {
        this.notificationService = notificationService;
        this.jobQueueService = jobQueueService;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${dos.notification.worker.redis-poll-ms:1000}")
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
                    log.debug("Redis consumer skipped notification job [{}] - already claimed or completed", jobId);
                    return;
                }
                executeJobWithHeartbeat(jobId, workerId, rawJson, leaseDuration);
            }
        } catch (Exception e) {
            long now = System.currentTimeMillis();
            long prev = lastRedisWarnAtMs.get();
            if (now - prev >= 30_000L && lastRedisWarnAtMs.compareAndSet(prev, now)) {
                log.warn("Redis notification queue poll failed (continuing with MySQL backup sweep): {}", e.getMessage());
            }
        }
    }

    @Scheduled(fixedDelayString = "${dos.notification.worker.db-sweep-ms:2000}")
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
                log.warn("Lease lost during notification dispatch job [{}] by worker [{}]", jobId, workerId);
                return;
            }
            jobQueueService.completeJob(jobId, workerId);
        } catch (Exception e) {
            log.error("Failed notification dispatch job [{}]: {}", jobId, e.getMessage());
            boolean retryable = !(e instanceof BusinessException be && be.getErrorCode() == ErrorCode.VALIDATION_FAILED);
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
        Long ticketId;
        String ticketNumber;
        Long ruleId;
        String eventType;
        String channel;
        String recipient;
        String subject;
        String message;

        try {
            JsonNode node = objectMapper.readTree(payloadJson);
            ticketId = node.hasNonNull("ticketId") ? node.get("ticketId").asLong() : null;
            ticketNumber = node.path("ticketNumber").asText("SYSTEM");
            ruleId = node.hasNonNull("ruleId") ? node.get("ruleId").asLong() : null;
            eventType = node.path("eventType").asText("");
            channel = node.path("channel").asText("EMAIL");
            recipient = node.path("recipient").asText("");
            subject = node.path("subject").asText("");
            message = node.path("message").asText("");

            if (eventType.isBlank() || recipient.isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "Notification job missing required eventType or recipient");
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Invalid notification job payload: " + e.getMessage());
        }

        NotificationDelivery delivery = notificationService.deliverImmediate(
                ticketId, ticketNumber, ruleId, eventType, channel, recipient, subject, message);
        if (delivery != null && "FAILED".equalsIgnoreCase(delivery.getStatus())) {
            throw new BusinessException(ErrorCode.INTEGRATION_UNAVAILABLE,
                    "Notification delivery failed: " + delivery.getErrorMessage());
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
        return "notif-worker-" + instanceId + "-" + Thread.currentThread().threadId();
    }
}
