package com.org.dos.support.service.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Webhook notification channel supporting Slack, Microsoft Teams, or generic JSON endpoints.
 * Validates target URLs against SSRF (private/loopback/link-local IPs) and avoids logging secret URLs (H-7).
 * Traceability: FR-25, §3.5
 */
@Component
public class WebhookNotificationChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(WebhookNotificationChannel.class);

    private final RestClient restClient;
    private final Environment environment;

    @Autowired
    public WebhookNotificationChannel(
            RestClient.Builder restClientBuilder,
            @Autowired(required = false) Environment environment) {
        this.restClient = restClientBuilder.build();
        this.environment = environment;
    }

    public WebhookNotificationChannel(RestClient.Builder restClientBuilder) {
        this(restClientBuilder, null);
    }

    public WebhookNotificationChannel(RestClient restClient) {
        this.restClient = restClient;
        this.environment = null;
    }

    @Override
    public String channelName() {
        return "WEBHOOK";
    }

    @Override
    public boolean supports(String channelType) {
        return "WEBHOOK".equalsIgnoreCase(channelType)
                || "SLACK".equalsIgnoreCase(channelType)
                || "TEAMS".equalsIgnoreCase(channelType);
    }

    @Override
    public DeliveryResult send(NotificationPayload payload) {
        String url = payload.recipient();
        URI targetUri = parseAndValidateWebhookUri(url);
        if (targetUri == null) {
            return DeliveryResult.skipped("Recipient is not a valid HTTP(S) webhook URL");
        }
        String safeHost = targetUri.getHost() != null ? targetUri.getHost() : "unknown-host";

        try {
            validateNoSsrfAddress(targetUri);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("eventType", payload.eventType());
            body.put("ticketId", payload.ticketId());
            body.put("ticketNumber", payload.ticketNumber());
            body.put("subject", payload.subject());
            body.put("text", "[" + payload.eventType() + "] " + payload.subject() + " - " + payload.message());
            body.put("message", payload.message());
            body.put("metadata", payload.metadata() != null ? payload.metadata() : Map.of());
            body.put("timestamp", Instant.now().toString());

            restClient.post()
                    .uri(targetUri)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();

            log.info("Dispatched WEBHOOK notification [{}] for ticket [{}] to host [{}]",
                    payload.eventType(), payload.ticketNumber(), safeHost);
            return DeliveryResult.sent();
        } catch (IllegalArgumentException ssrfEx) {
            log.warn("Blocked unsafe webhook target host [{}]: {}", safeHost, ssrfEx.getMessage());
            return DeliveryResult.failed(ssrfEx.getMessage());
        } catch (Exception ex) {
            log.warn("Webhook notification failed for host [{}]: {}", safeHost, ex.getMessage());
            return DeliveryResult.failed(ex.getMessage());
        }
    }

    private URI parseAndValidateWebhookUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null) {
                return null;
            }
            boolean isHttps = "https".equalsIgnoreCase(scheme);
            boolean isHttp = "http".equalsIgnoreCase(scheme);
            if (!isHttps && !isHttp) {
                return null;
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            return uri;
        } catch (Exception ex) {
            return null;
        }
    }

    private void validateNoSsrfAddress(URI uri) {
        boolean isProd = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod");
        if (isProd && !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("Production webhooks require HTTPS scheme");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Webhook URI missing host");
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (Exception e) {
            throw new IllegalArgumentException("Unable to resolve webhook host: " + host);
        }
        if (addresses.length == 0) {
            throw new IllegalArgumentException("No DNS addresses resolved for webhook host: " + host);
        }
        for (InetAddress addr : addresses) {
            if (isBlockedAddress(addr)) {
                throw new IllegalArgumentException("Webhook target resolves to blocked private/internal network address");
            }
        }
    }

    static boolean isBlockedAddress(InetAddress addr) {
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] raw = addr.getAddress();
        if (addr instanceof Inet4Address && raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 127.0.0.0/8, 169.254.0.0/16, 172.16.0.0/12, 192.168.0.0/16
            if (b0 == 0 || b0 == 127) {
                return true;
            }
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return true;
            }
            if (b0 == 169 && b1 == 254) {
                return true;
            }
            if (b0 == 10) {
                return true;
            }
            if (b0 == 172 && b1 >= 16 && b1 <= 31) {
                return true;
            }
            if (b0 == 192 && b1 == 168) {
                return true;
            }
        } else if (addr instanceof Inet6Address && raw.length == 16) {
            int b0 = raw[0] & 0xFF;
            // Unique Local IPv6 fc00::/7 (fc00:: - fdff::)
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
        }
        return false;
    }
}
