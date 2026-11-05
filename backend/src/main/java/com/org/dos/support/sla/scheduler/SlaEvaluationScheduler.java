package com.org.dos.support.sla.scheduler;

import com.org.dos.support.common.lock.DistributedLockService;
import com.org.dos.support.sla.service.SlaCalculationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled background job executing the 1-minute SLA evaluation sweep.
 * Uses Redisson distributed locking to prevent duplicate runs in multi-instance deployments.
 * Traceability: FR-15, FR-16, NFR-15
 */
@Component
@ConditionalOnProperty(name = "app.sla.scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class SlaEvaluationScheduler {

    private static final Logger log = LoggerFactory.getLogger(SlaEvaluationScheduler.class);
    private static final String LOCK_KEY = "dos:locks:sla-sweep";

    private final SlaCalculationService slaCalculationService;
    private final DistributedLockService distributedLockService;

    public SlaEvaluationScheduler(
            SlaCalculationService slaCalculationService,
            DistributedLockService distributedLockService) {
        this.slaCalculationService = slaCalculationService;
        this.distributedLockService = distributedLockService;
    }

    /**
     * Executes the periodic SLA evaluation sweep with distributed locking.
     * Wait time: 5s, Lease time: 55s (sweep runs every 60s).
     */
    @Scheduled(fixedDelayString = "${app.sla.sweep-interval-ms:60000}", initialDelay = 10000)
    public void sweepSlaStatuses() {
        distributedLockService.executeWithLock(LOCK_KEY, 5, 55, () -> {
            try {
                log.debug("Starting distributed SLA evaluation sweep [{}]...", LOCK_KEY);
                SlaCalculationService.SlaSweepSummary summary = slaCalculationService.evaluateSlaStatuses();
                if (summary.newlyAtRisk() > 0 || summary.newlyBreached() > 0) {
                    log.info("SLA Sweep completed: {} evaluated, {} newly at-risk, {} newly breached",
                            summary.totalEvaluated(), summary.newlyAtRisk(), summary.newlyBreached());
                } else {
                    log.debug("SLA Sweep completed: {} evaluated, no new risks or breaches", summary.totalEvaluated());
                }
            } catch (Exception e) {
                log.error("Error during SLA evaluation sweep: {}", e.getMessage(), e);
            }
        });
    }
}
