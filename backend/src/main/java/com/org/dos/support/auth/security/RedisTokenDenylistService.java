package com.org.dos.support.auth.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Redis-backed token denylist service with local concurrent hashmap fallback.
 * Traceability: FR-40, NFR-17
 */
@Service
public class RedisTokenDenylistService implements TokenDenylistService {

    private static final Logger log = LoggerFactory.getLogger(RedisTokenDenylistService.class);
    private static final String DENYLIST_PREFIX = "dos:auth:denylist:";

    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<String, Long> localFallbackMap = new ConcurrentHashMap<>();

    public RedisTokenDenylistService() {
        this.redisTemplate = null;
    }

    @Autowired
    public RedisTokenDenylistService(@Autowired(required = false) StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void revokeToken(String tokenId, long remainingValidityMs) {
        if (tokenId == null || remainingValidityMs <= 0) {
            return;
        }

        try {
            if (redisTemplate != null) {
                redisTemplate.opsForValue().set(DENYLIST_PREFIX + tokenId, "REVOKED", remainingValidityMs, TimeUnit.MILLISECONDS);
                log.debug("Token [{}] added to Redis denylist for {}ms", tokenId, remainingValidityMs);
                return;
            }
        } catch (Exception e) {
            log.warn("Redis unavailable during token revocation, falling back to local memory: {}", e.getMessage());
        }

        localFallbackMap.put(tokenId, System.currentTimeMillis() + remainingValidityMs);
    }

    @Override
    public boolean isRevoked(String tokenId) {
        if (tokenId == null) {
            return false;
        }

        try {
            if (redisTemplate != null) {
                Boolean hasKey = redisTemplate.hasKey(DENYLIST_PREFIX + tokenId);
                if (Boolean.TRUE.equals(hasKey)) {
                    return true;
                }
            }
        } catch (Exception e) {
            log.warn("Redis check failed, falling back to local memory: {}", e.getMessage());
        }

        Long expiry = localFallbackMap.get(tokenId);
        if (expiry != null) {
            if (System.currentTimeMillis() > expiry) {
                localFallbackMap.remove(tokenId);
                return false;
            }
            return true;
        }

        return false;
    }
}
