package com.org.dos.support.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.common.error.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Validates Origin/Referer allowlists and double-submit CSRF tokens (XSRF-TOKEN + X-XSRF-TOKEN)
 * or trusted custom headers (X-Requested-With) on state-changing cookie-bearing requests.
 * Traceability: §10, NFR-01, P2 §3.1
 */
@Component
public class CsrfOriginValidationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(CsrfOriginValidationFilter.class);
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private final ObjectMapper objectMapper;
    private final Set<String> allowedOrigins;

    @Autowired
    public CsrfOriginValidationFilter(
            @Autowired(required = false) ObjectMapper objectMapper,
            @Value("${dos.cors.allowed-origins:}") String allowedOriginsConfig) {
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        if (allowedOriginsConfig != null && !allowedOriginsConfig.isBlank()) {
            this.allowedOrigins = Arrays.stream(allowedOriginsConfig.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(this::normalizeOrigin)
                    .collect(Collectors.toSet());
        } else {
            this.allowedOrigins = Set.of(
                    "http://localhost",
                    "http://localhost:80",
                    "https://localhost",
                    "http://localhost:5173",
                    "http://localhost:3000",
                    "http://127.0.0.1",
                    "http://127.0.0.1:80",
                    "http://127.0.0.1:5173"
            );
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String method = request.getMethod();
        if (method == null || SAFE_METHODS.contains(method.toUpperCase())) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        if (isSignatureProtectedWebhook(path) || "/api/v1/auth/login".equals(path) || "/api/v1/auth/dev-login".equals(path)) {
            filterChain.doFilter(request, response);
            return;
        }

        String origin = request.getHeader("Origin");
        String referer = request.getHeader("Referer");

        if (origin != null && !origin.isBlank() && !isTrustedOrigin(origin)) {
            rejectCsrf(response, path, "Untrusted Origin header");
            return;
        }
        if ((origin == null || origin.isBlank()) && referer != null && !referer.isBlank() && !isTrustedOrigin(referer)) {
            rejectCsrf(response, path, "Untrusted Referer header");
            return;
        }

        boolean hasCookies = request.getCookies() != null && request.getCookies().length > 0;
        if (!hasCookies) {
            // Pure stateless Bearer API request without browser cookies
            filterChain.doFilter(request, response);
            return;
        }

        String xsrfCookie = extractCookie(request, "XSRF-TOKEN");
        String xsrfHeader = request.getHeader("X-XSRF-TOKEN");
        if (xsrfCookie != null && !xsrfCookie.isBlank()) {
            if (xsrfHeader == null || !constantTimeEquals(xsrfCookie, xsrfHeader)) {
                rejectCsrf(response, path, "Missing or invalid X-XSRF-TOKEN header");
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        // Fallback when XSRF-TOKEN cookie wasn't attached: require trusted Origin/Referer AND X-Requested-With
        boolean hasTrustedOrigin = (origin != null && !origin.isBlank() && isTrustedOrigin(origin))
                || (referer != null && !referer.isBlank() && isTrustedOrigin(referer));
        String xRequestedWith = request.getHeader("X-Requested-With");
        if (hasTrustedOrigin && xRequestedWith != null && !xRequestedWith.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }

        rejectCsrf(response, path, "Cookie-authenticated state-changing request missing CSRF token or trusted Origin + X-Requested-With");
    }

    private boolean isSignatureProtectedWebhook(String path) {
        return "/api/v1/integrations/assignment/callback".equals(path)
                || "/api/v1/integrations/jira/webhook".equals(path)
                || "/api/v1/integrations/ado/webhook".equals(path);
    }

    private boolean isTrustedOrigin(String candidate) {
        String normalized = normalizeOrigin(candidate);
        return normalized != null && allowedOrigins.contains(normalized);
    }

    private String normalizeOrigin(String raw) {
        try {
            URI uri = URI.create(raw.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            int port = uri.getPort();
            String base = uri.getScheme().toLowerCase() + "://" + uri.getHost().toLowerCase();
            return port > 0 ? base + ":" + port : base;
        } catch (Exception e) {
            return null;
        }
    }

    private String extractCookie(HttpServletRequest request, String name) {
        if (request.getCookies() == null) return null;
        return Arrays.stream(request.getCookies())
                .filter(c -> name.equals(c.getName()))
                .map(Cookie::getValue)
                .findFirst()
                .orElse(null);
    }

    private boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.trim().getBytes(StandardCharsets.UTF_8),
                b.trim().getBytes(StandardCharsets.UTF_8)
        );
    }

    private void rejectCsrf(HttpServletResponse response, String path, String detail) throws IOException {
        log.warn("CSRF/Origin validation rejected request to [{}]: {}", path, detail);
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ErrorResponse body = new ErrorResponse(
                HttpStatus.FORBIDDEN.value(),
                HttpStatus.FORBIDDEN.getReasonPhrase(),
                ErrorCode.ACCESS_DENIED.name(),
                "CSRF validation failed",
                path,
                null
        );
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
