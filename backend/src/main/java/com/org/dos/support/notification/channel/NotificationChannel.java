package com.org.dos.support.notification.channel;

import java.util.Map;

/**
 * Channel abstraction for asynchronous notification delivery (Email, Webhook).
 * Traceability: FR-25, §3.5
 */
public interface NotificationChannel {

    String channelName();

    boolean supports(String channelType);

    DeliveryResult send(NotificationPayload payload);

    record NotificationPayload(
            Long ticketId,
            String ticketNumber,
            String eventType,
            String recipient,
            String subject,
            String message,
            Map<String, Object> metadata
    ) {}

    record DeliveryResult(boolean delivered, String status, String errorMessage) {
        public static DeliveryResult sent() {
            return new DeliveryResult(true, "SENT", null);
        }

        public static DeliveryResult skipped(String reason) {
            return new DeliveryResult(false, "SKIPPED", reason);
        }

        public static DeliveryResult failed(String error) {
            return new DeliveryResult(false, "FAILED", error);
        }
    }
}
