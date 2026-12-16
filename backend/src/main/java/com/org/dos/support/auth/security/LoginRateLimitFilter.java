package com.org.dos.support.auth.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.common.error.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Sliding-window rate limiter on POST /api/v1/auth/login and POST /api/v1/auth/refresh
 * enforcing IP and per-username quotas backed by Redis with a bounded in-memory fallback.
 * Traceability: §10, NFR-17, P2 §3.1
 */
@Component
public class LoginRateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(LoginRateLimitFilter.class);
    private static final long WINDOW_MS = 60_000L;
    private static final long WINDOW_TTL_SECONDS = 65L;
    private static final int MAX_MEMORY_BUCKETS = 10_000;
    private static final int MAX_LOGIN_BODY_BYTES = 4096;

    private static final DefaultRedisScript<Long> SLIDING_WINDOW_SCRIPT = createSlidingWindowScript();

    private static DefaultRedisScript<Long> createSlidingWindowScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setResultType(Long.class);
        script.setScriptText("""
                local key = KEYS[1]
                local now = tonumber(ARGV[1])
                local windowMs = tonumber(ARGV[2])
                local limit = tonumber(ARGV[3])
                local member = ARGV[4]
                local ttlSec = tonumber(ARGV[5])
                redis.call('ZREMRANGEBYSCORE', key, '-inf', now - windowMs)
                local count = redis.call('ZCARD', key)
                if count >= limit then
                  return 0
                end
                redis.call('ZADD', key, now, member)
                redis.call('EXPIRE', key, ttlSec)
                return 1
                """);
        return script;
    }

    private final StringRedisTemplate redisTemplate;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    private final boolean enabled;
    private final int ipLimitPerMinute;
    private final int userLimitPerMinute;

    private final ConcurrentHashMap<String, Deque<Long>> fallbackBuckets = new ConcurrentHashMap<>();

    @Autowired
    public LoginRateLimitFilter(
            @Autowired(required = false) StringRedisTemplate redisTemplate,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) ObjectMapper objectMapper,
            @Value("${dos.auth.rate-limit.enabled:true}") boolean enabled,
            @Value("${dos.auth.rate-limit.ip-per-minute:10}") int ipLimitPerMinute,
            @Value("${dos.auth.rate-limit.user-per-minute:5}") int userLimitPerMinute) {
        this.redisTemplate = redisTemplate;
        this.auditService = auditService;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.enabled = enabled;
        this.ipLimitPerMinute = Math.max(1, ipLimitPerMinute);
        this.userLimitPerMinute = Math.max(1, userLimitPerMinute);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        if (!enabled || !"POST".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        boolean isLogin = "/api/v1/auth/login".equals(path);
        boolean isRefresh = "/api/v1/auth/refresh".equals(path);
        if (!isLogin && !isRefresh) {
            filterChain.doFilter(request, response);
            return;
        }

        String clientIp = extractClientIp(request);
        HttpServletRequest downstreamRequest = request;
        String username = null;

        if (isLogin) {
            if (request.getContentLengthLong() > MAX_LOGIN_BODY_BYTES) {
                rejectPayloadTooLarge(response, path, clientIp);
                return;
            }
            byte[] bodyBytes = readBoundedBody(request.getInputStream(), MAX_LOGIN_BODY_BYTES);
            if (bodyBytes == null) {
                rejectPayloadTooLarge(response, path, clientIp);
                return;
            }
            downstreamRequest = new CachedBodyRequestWrapper(request, bodyBytes);
            username = extractUsername(bodyBytes);
        }

        if (!allowRequest("auth:rl:ip:" + clientIp, ipLimitPerMinute)) {
            rejectRateLimited(response, path, clientIp, username, "ip_limit_exceeded");
            return;
        }

        if (isLogin && username != null && !username.isBlank()) {
            String normalizedUser = username.trim().toLowerCase();
            if (!allowRequest("auth:rl:user:" + normalizedUser, userLimitPerMinute)) {
                rejectRateLimited(response, path, clientIp, normalizedUser, "username_limit_exceeded");
                return;
            }
        }

        filterChain.doFilter(downstreamRequest, response);
    }

    public void clearBuckets() {
        fallbackBuckets.clear();
    }

    private boolean allowRequest(String key, int limit) {
        long nowMs = System.currentTimeMillis();
        if (redisTemplate != null) {
            try {
                Long allowed = redisTemplate.execute(
                        SLIDING_WINDOW_SCRIPT,
                        List.of(key),
                        String.valueOf(nowMs),
                        String.valueOf(WINDOW_MS),
                        String.valueOf(limit),
                        nowMs + "-" + UUID.randomUUID(),
                        String.valueOf(WINDOW_TTL_SECONDS)
                );
                if (allowed != null) {
                    return allowed == 1L;
                }
            } catch (Exception ex) {
                log.debug("Redis rate-limit fallback for key [{}]: {}", key, ex.getMessage());
            }
        }
        return allowInMemory(key, limit, nowMs);
    }

    private boolean allowInMemory(String key, int limit, long nowMs) {
        if (fallbackBuckets.size() > MAX_MEMORY_BUCKETS && !fallbackBuckets.containsKey(key)) {
            fallbackBuckets.entrySet().removeIf(e -> {
                synchronized (e.getValue()) {
                    pruneExpired(e.getValue(), nowMs);
                    return e.getValue().isEmpty();
                }
            });
            if (fallbackBuckets.size() > MAX_MEMORY_BUCKETS) {
                fallbackBuckets.clear();
            }
        }

        Deque<Long> window = fallbackBuckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (window) {
            pruneExpired(window, nowMs);
            if (window.size() >= limit) {
                return false;
            }
            window.addLast(nowMs);
            return true;
        }
    }

    private void pruneExpired(Deque<Long> window, long nowMs) {
        long cutoff = nowMs - WINDOW_MS;
        while (!window.isEmpty() && window.peekFirst() <= cutoff) {
            window.pollFirst();
        }
    }

    private byte[] readBoundedBody(InputStream inputStream, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(maxBytes, 1024));
        byte[] buffer = new byte[1024];
        int total = 0;
        int read;
        while ((read = inputStream.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
            baos.write(buffer, 0, read);
        }
        return baos.toByteArray();
    }

    private void rejectPayloadTooLarge(HttpServletResponse response, String path, String clientIp) throws IOException {
        log.warn("Rejected oversized login payload (> {} bytes) on [{}] from ip [{}]",
                MAX_LOGIN_BODY_BYTES, path, clientIp);
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ErrorResponse body = new ErrorResponse(
                HttpStatus.PAYLOAD_TOO_LARGE.value(),
                HttpStatus.PAYLOAD_TOO_LARGE.getReasonPhrase(),
                "VALIDATION_FAILED",
                "Login request payload exceeds maximum allowed size of " + MAX_LOGIN_BODY_BYTES + " bytes.",
                path,
                null
        );
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private void rejectRateLimited(HttpServletResponse response, String path, String clientIp, String username, String reason)
            throws IOException {
        log.warn("Auth rate limit triggered on [{}] for ip [{}] reason [{}]", path, clientIp, reason);
        if (auditService != null) {
            try {
                auditService.logSecurityEvent(
                        "AUTH",
                        username != null && !username.isBlank() ? username : clientIp,
                        "AUTH_RATE_LIMITED",
                        username != null && !username.isBlank() ? username : clientIp,
                        "ANONYMOUS",
                        null,
                        Map.of("path", path, "ip", clientIp, "reason", reason)
                );
            } catch (Exception ignored) {
                // Never mask 429 response
            }
        }

        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", "60");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ErrorResponse body = new ErrorResponse(
                HttpStatus.TOO_MANY_REQUESTS.value(),
                HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(),
                "RATE_LIMIT_EXCEEDED",
                "Too many authentication attempts. Please wait before retrying.",
                path,
                null
        );
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private String extractUsername(byte[] bodyBytes) {
        if (bodyBytes == null || bodyBytes.length == 0) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(bodyBytes);
            return node.hasNonNull("username") ? node.get("username").asText() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String extractClientIp(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        return (remote != null && !remote.isBlank()) ? remote : "unknown";
    }

    private static final class CachedBodyRequestWrapper extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequestWrapper(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body != null ? body : new byte[0];
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bais = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return bais.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                    // Synchronous stream
                }

                @Override
                public int read() {
                    return bais.read();
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
