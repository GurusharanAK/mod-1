package com.org.dos.support.common.logging;

import ch.qos.logback.classic.pattern.MessageConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

import java.util.regex.Pattern;

/**
 * Logback converter that redacts secrets, Bearer tokens, credentials, SSNs, and payment card numbers
 * before messages are written to console or file appenders.
 * Traceability: §10, NFR-01, P2 §3.1
 */
public class SanitizingMessageConverter extends MessageConverter {

    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9\\-._~+/]+=*");
    private static final Pattern KV_SECRET_PATTERN =
            Pattern.compile("(?i)(password|passwd|secret|api[_-]?key|access[_-]?token|refresh[_-]?token)\\s*([=:])\\s*[^\\s,;\"'}]+");
    private static final Pattern SSN_PATTERN =
            Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b");
    private static final Pattern CARD_PATTERN =
            Pattern.compile("\\b(?:\\d[ -]*?){13,16}\\b");

    @Override
    public String convert(ILoggingEvent event) {
        return redact(super.convert(event));
    }

    public static String redact(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String sanitized = BEARER_PATTERN.matcher(raw).replaceAll("Bearer [REDACTED]");
        sanitized = KV_SECRET_PATTERN.matcher(sanitized).replaceAll("$1$2[REDACTED]");
        sanitized = SSN_PATTERN.matcher(sanitized).replaceAll("[REDACTED_SSN]");
        sanitized = CARD_PATTERN.matcher(sanitized).replaceAll("[REDACTED_CARD]");
        return sanitized;
    }
}
