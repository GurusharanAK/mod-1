package com.org.dos.support.common.lock;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

/**
 * Service managing distributed locks using Redisson with fail-safe Redis error handling,
 * watchdog support when {@code leaseTimeSeconds <= 0}, and {@code waitTimeSeconds == 0} non-blocking locks.
 * Traceability: NFR-15, §3.5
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

        RLock lock;
        boolean acquired = false;
        long waitSeconds = Math.max(0L, waitTimeSeconds);
        try {
            lock = redissonClient.getLock(lockKey);
            acquired = (leaseTimeSeconds <= 0)
                    ? lock.tryLock(waitSeconds, TimeUnit.SECONDS)
                    : lock.tryLock(waitSeconds, leaseTimeSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while waiting for distributed lock [{}]: {}", lockKey, e.getMessage());
            return false;
        } catch (RuntimeException e) {
            log.warn("Redis distributed lock unavailable for [{}]; degrading gracefully to local execution: {}",
                    lockKey, e.getMessage());
            task.run();
            return true;
        }

        if (!acquired) {
            log.debug("Could not acquire distributed lock [{}], skipping task execution on this instance", lockKey);
            return false;
        }

        try {
            log.debug("Acquired distributed lock [{}]", lockKey);
            task.run();
            return true;
        } finally {
            try {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                    log.debug("Released distributed lock [{}]", lockKey);
                }
            } catch (RuntimeException e) {
                log.warn("Error releasing lock [{}]: {}", lockKey, e.getMessage());
            }
        }
    }
}
