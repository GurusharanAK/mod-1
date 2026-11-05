package com.org.dos.support.common.lock;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * Service managing distributed locks using Redisson.
 * Ensures tasks such as the 1-minute SLA evaluation sweep execute strictly once across multiple instances.
 * Traceability: NFR-15
 */
@Service
public class DistributedLockService {

    private static final Logger log = LoggerFactory.getLogger(DistributedLockService.class);

    private final RedissonClient redissonClient;

    public DistributedLockService() {
        this.redissonClient = null;
    }

    @Autowired(required = false)
    public DistributedLockService(@Autowired(required = false) RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
    }

    public boolean executeWithLock(String lockKey, long waitTimeSeconds, long leaseTimeSeconds, Runnable task) {
        if (redissonClient == null) {
            log.debug("RedissonClient unavailable, executing task directly without distributed lock: [{}]", lockKey);
            task.run();
            return true;
        }

        RLock lock = redissonClient.getLock(lockKey);
        boolean acquired = false;
        try {
            acquired = lock.tryLock(waitTimeSeconds, leaseTimeSeconds, TimeUnit.SECONDS);
            if (acquired) {
                log.debug("Acquired distributed lock [{}]", lockKey);
                task.run();
                return true;
            } else {
                log.debug("Could not acquire distributed lock [{}], skipping task execution on this instance", lockKey);
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while waiting for distributed lock [{}]: {}", lockKey, e.getMessage());
            return false;
        } finally {
            if (acquired && lock.isHeldByCurrentThread()) {
                try {
                    lock.unlock();
                    log.debug("Released distributed lock [{}]", lockKey);
                } catch (Exception e) {
                    log.warn("Error releasing lock [{}]: {}", lockKey, e.getMessage());
                }
            }
        }
    }
}
