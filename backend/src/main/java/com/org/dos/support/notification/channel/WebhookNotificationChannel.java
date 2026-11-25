package com.org.dos.support.notification.channel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Webhook notification channel supporting Slack, Microsoft Teams, or generic JSON endpoints.
 * Traceability: FR-25, §3.5
 */
@Component
public class WebhookNotificationChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(WebhookNotificationChannel.class);

    private final RestClient restClient;

    @Autowired
    public WebhookNotificationChannel(RestClient.Builder restClientBuilder) {
        this.restClient = restClientBuilder.build();
    }

    public WebhookNotificationChannel(RestClient restClient) {
        this.restClient = restClient;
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
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return DeliveryResult.skipped("Recipient is not a valid HTTP(S) webhook URL");
        }
        try {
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
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();

            log.info("Dispatched WEBHOOK notification [{}] for ticket [{}] to [{}]",
                    payload.eventType(), payload.ticketNumber(), url);
            return DeliveryResult.sent();
        } catch (Exception ex) {
            log.warn("Webhook notification failed for [{}]: {}", url, ex.getMessage());
            return DeliveryResult.failed(ex.getMessage());
        }
    }
}
