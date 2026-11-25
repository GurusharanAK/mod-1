package com.org.dos.support.admin.service;

import com.org.dos.support.admin.model.SystemConfiguration;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;

/**
 * Runtime dynamic configuration reader with Redis read-through caching (TTL 5m)
 * and database fallback so admin updates take effect immediately without restart.
 * Traceability: FR-38, NFR-11, §3.5
 */
@Service
public class DynamicConfigService {

    private static final Logger log = LoggerFactory.getLogger(DynamicConfigService.class);
    private static final String KEY_PREFIX = "dos:config:";
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);

    private final SystemConfigurationRepository configRepository;
    private final StringRedisTemplate redisTemplate;

    public DynamicConfigService(
            SystemConfigurationRepository configRepository,
            @Autowired(required = false) StringRedisTemplate redisTemplate) {
        this.configRepository = configRepository;
        this.redisTemplate = redisTemplate;
    }

    public Optional<String> getRaw(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        String redisKey = KEY_PREFIX + key;
        if (redisTemplate != null) {
            try {
                String cached = redisTemplate.opsForValue().get(redisKey);
                if (cached != null) {
                    return Optional.of(cached);
                }
            } catch (RuntimeException ex) {
                log.debug("Redis read failed for dynamic config key [{}]: {}", key, ex.getMessage());
            }
        }

        Optional<String> dbVal = configRepository.findByConfigKey(key)
                .map(SystemConfiguration::getConfigValue);

        if (dbVal.isPresent() && redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(redisKey, dbVal.get(), CACHE_TTL);
            } catch (RuntimeException ex) {
                log.debug("Redis cache populate failed for dynamic config key [{}]: {}", key, ex.getMessage());
            }
        }
        return dbVal;
    }

    public String getString(String key, String defaultValue) {
        return getRaw(key).filter(s -> !s.isBlank()).orElse(defaultValue);
    }

    public int getInt(String key, int defaultValue) {
        return getRaw(key).map(val -> {
            try {
                return Integer.parseInt(val.trim());
            } catch (NumberFormatException ex) {
                log.warn("Invalid integer value '{}' for config key [{}], using default {}", val, key, defaultValue);
                return defaultValue;
            }
        }).orElse(defaultValue);
    }

    public long getLong(String key, long defaultValue) {
        return getRaw(key).map(val -> {
            try {
                return Long.parseLong(val.trim());
            } catch (NumberFormatException ex) {
                log.warn("Invalid long value '{}' for config key [{}], using default {}", val, key, defaultValue);
                return defaultValue;
            }
        }).orElse(defaultValue);
    }

    public BigDecimal getDecimal(String key, BigDecimal defaultValue) {
        return getRaw(key).map(val -> {
            try {
                return new BigDecimal(val.trim());
            } catch (Exception ex) {
                log.warn("Invalid decimal value '{}' for config key [{}], using default {}", val, key, defaultValue);
                return defaultValue;
            }
        }).orElse(defaultValue);
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        return getRaw(key).map(val -> {
            String trimmed = val.trim().toLowerCase();
            if ("true".equals(trimmed)) return true;
            if ("false".equals(trimmed)) return false;
            return defaultValue;
        }).orElse(defaultValue);
    }

    public void evict(String key) {
        if (redisTemplate != null && key != null) {
            try {
                redisTemplate.delete(KEY_PREFIX + key);
            } catch (RuntimeException ex) {
                log.debug("Redis evict failed for key [{}]: {}", key, ex.getMessage());
            }
        }
    }
}
