package com.org.dos.support.common.metrics;

import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Publishes domain Micrometer metrics (counters, timers, gauges) for Prometheus scraping (NFR-09).
 */
@Service
public class SupportMetricsService {

    private final MeterRegistry meterRegistry;
    private final AtomicInteger redisOutageState = new AtomicInteger(0);
    private final AtomicInteger deadLetterCount = new AtomicInteger(0);

    @Autowired
    public SupportMetricsService(
            MeterRegistry meterRegistry,
            @Autowired(required = false) JobQueueBackupRepository jobQueueBackupRepository) {
        this.meterRegistry = meterRegistry;

        Gauge.builder("dos.queue.redis.outage", redisOutageState, AtomicInteger::get)
                .description("1 when Redis outage fallback is active, 0 otherwise")
                .register(meterRegistry);

        Gauge.builder("dos.queue.dead_letter.count", () -> {
            if (jobQueueBackupRepository != null) {
                try {
                    long total = jobQueueBackupRepository.findByStatus(JobStatus.DEAD_LETTER, PageRequest.of(0, 1))
                            .getTotalElements();
                    deadLetterCount.set((int) Math.min(Integer.MAX_VALUE, total));
                } catch (Exception ignored) {
                    // Preserve last known value during transient DB errors
                }
            }
            return deadLetterCount.get();
        }).description("Current number of queue jobs in DEAD_LETTER state").register(meterRegistry);
    }

    public void recordTicketSubmitted(String submissionType) {
        Counter.builder("dos.tickets.submitted")
                .tag("submission_type", submissionType != null ? submissionType : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordAiTriage(Duration duration, String outcome) {
        Timer.builder("dos.ai.triage.duration")
                .tag("outcome", outcome != null ? outcome : "unknown")
                .register(meterRegistry)
                .record(duration != null ? duration : Duration.ZERO);

        Counter.builder("dos.ai.triage.outcome")
                .tag("result", outcome != null ? outcome : "unknown")
                .register(meterRegistry)
                .increment();
    }

    public void setRedisOutage(boolean outage) {
        redisOutageState.set(outage ? 1 : 0);
    }

    public void recordSlaWarning(String priority, String targetType) {
        Counter.builder("dos.sla.warnings")
                .tag("priority", priority != null ? priority : "UNKNOWN")
                .tag("target_type", targetType != null ? targetType : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordSlaBreach(String priority, String targetType) {
        Counter.builder("dos.sla.breaches")
                .tag("priority", priority != null ? priority : "UNKNOWN")
                .tag("target_type", targetType != null ? targetType : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordIntegrationFailure(String system) {
        Counter.builder("dos.integrations.failures")
                .tag("system", system != null ? system : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordAuthLockout() {
        Counter.builder("dos.auth.lockouts")
                .register(meterRegistry)
                .increment();
    }
}
