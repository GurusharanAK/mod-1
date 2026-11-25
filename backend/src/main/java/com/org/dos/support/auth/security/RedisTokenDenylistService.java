package com.org.dos.support.auth.security;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Dual-layer token denylist backed by Redis with a bounded local {@link ConcurrentHashMap}
 * fail-safe mirror so revocation persists even if Redis experiences transient errors or restarts
 * during an access token's lifetime.
 * Traceability: FR-40, NFR-17, §3.2
 */
@Service
public class RedisTokenDenylistService implements TokenDenylistService {

    private static final Logger log = LoggerFactory.getLogger(RedisTokenDenylistService.class);
    private static final String DENYLIST_PREFIX = "dos:auth:denylist:";
    private static final String REVOKED_BEFORE_PREFIX = "dos:auth:revoked-before:";
    private static final int MAX_LOCAL_ENTRIES = 10_000;
    private static final Duration USER_WATERMARK_TTL = Duration.ofDays(7);

    private final StringRedisTemplate redisTemplate;
    private final MeterRegistry meterRegistry;
    private final ConcurrentHashMap<String, Instant> localDenylist = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Instant> localUserRevokedBefore = new ConcurrentHashMap<>();

    public RedisTokenDenylistService() {
        this((StringRedisTemplate) null, null);
    }

    public RedisTokenDenylistService(StringRedisTemplate redisTemplate) {
        this(redisTemplate, null);
    }

    @Autowired
    public RedisTokenDenylistService(
            @Autowired(required = false) StringRedisTemplate redisTemplate,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.redisTemplate = redisTemplate;
        this.meterRegistry = meterRegistryProvider != null ? meterRegistryProvider.getIfAvailable() : null;
    }

    @Override
    public void revokeToken(String tokenId, long remainingValidityMs) {
        if (tokenId == null || tokenId.isBlank()) {
            return;
        }
        long ttlMs = Math.max(remainingValidityMs, 1000L);
        Instant expiresAt = Instant.now().plusMillis(ttlMs);

        // Always write to local bounded cache as fail-safe
        evictIfNeeded(localDenylist);
        localDenylist.put(tokenId, expiresAt);

        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(
                        DENYLIST_PREFIX + tokenId,
                        "revoked",
                        ttlMs,
                        TimeUnit.MILLISECONDS
                );
            } catch (RuntimeException ex) {
                log.warn("Redis unavailable during token denylist write for jti={}; using local fail-safe cache: {}",
                        tokenId, ex.getMessage());
                recordRedisFallback("write");
            }
        }
    }

    @Override
    public boolean isRevoked(String tokenId) {
        if (tokenId == null || tokenId.isBlank()) {
            return false;
        }
        Instant localExpiry = localDenylist.get(tokenId);
        if (localExpiry != null) {
            if (localExpiry.isAfter(Instant.now())) {
                return true;
            }
            localDenylist.remove(tokenId, localExpiry);
        }

        if (redisTemplate != null) {
            try {
                Boolean exists = redisTemplate.hasKey(DENYLIST_PREFIX + tokenId);
                return Boolean.TRUE.equals(exists);
            } catch (RuntimeException ex) {
                log.warn("Redis unavailable during token denylist lookup for jti={}; relying on local fail-safe cache: {}",
                        tokenId, ex.getMessage());
                recordRedisFallback("read");
            }
        }
        return false;
    }

    @Override
    public void revokeUserTokensBefore(Long userId, Instant revokedBefore) {
        if (userId == null || revokedBefore == null) {
            return;
        }
        if (localUserRevokedBefore.size() >= MAX_LOCAL_ENTRIES) {
            Iterator<Map.Entry<Long, Instant>> it = localUserRevokedBefore.entrySet().iterator();
            int removed = 0;
            while (it.hasNext() && removed < 1000) {
                it.next();
                it.remove();
                removed++;
            }
        }
        localUserRevokedBefore.merge(userId, revokedBefore,
                (existing, incoming) -> incoming.isAfter(existing) ? incoming : existing);

        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(
                        REVOKED_BEFORE_PREFIX + userId,
                        String.valueOf(revokedBefore.toEpochMilli()),
                        USER_WATERMARK_TTL
                );
            } catch (RuntimeException ex) {
                log.warn("Redis unavailable during revoked-before write for userId={}: {}", userId, ex.getMessage());
                recordRedisFallback("watermark_write");
            }
        }
    }

    @Override
    public boolean isUserTokenRevoked(Long userId, Instant issuedAt) {
        if (userId == null || issuedAt == null) {
            return false;
        }
        Instant localWatermark = localUserRevokedBefore.get(userId);
        if (localWatermark != null && !issuedAt.isAfter(localWatermark)) {
            return true;
        }
        if (redisTemplate != null) {
            try {
                String raw = redisTemplate.opsForValue().get(REVOKED_BEFORE_PREFIX + userId);
                if (raw != null && !raw.isBlank()) {
                    Instant redisWatermark = Instant.ofEpochMilli(Long.parseLong(raw.trim()));
                    localUserRevokedBefore.merge(userId, redisWatermark,
                            (existing, incoming) -> incoming.isAfter(existing) ? incoming : existing);
                    return !issuedAt.isAfter(redisWatermark);
                }
            } catch (RuntimeException ex) {
                log.warn("Redis unavailable during revoked-before read for userId={}: {}", userId, ex.getMessage());
                recordRedisFallback("watermark_read");
            }
        }
        return false;
    }

    private void evictIfNeeded(ConcurrentHashMap<String, Instant> map) {
        if (map.size() < MAX_LOCAL_ENTRIES) {
            return;
        }
        Instant now = Instant.now();
        map.entrySet().removeIf(entry -> !entry.getValue().isAfter(now));
        if (map.size() >= MAX_LOCAL_ENTRIES) {
            Iterator<String> it = map.keySet().iterator();
            int removed = 0;
            while (it.hasNext() && removed < 1000) {
                it.next();
                it.remove();
                removed++;
            }
        }
    }

    private void recordRedisFallback(String op) {
        if (meterRegistry != null) {
            meterRegistry.counter("dos.auth.denylist.redis_fallback", "operation", op).increment();
        }
    }
}
