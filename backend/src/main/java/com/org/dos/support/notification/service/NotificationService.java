package com.org.dos.support.notification.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.notification.channel.NotificationChannel;
import com.org.dos.support.notification.model.NotificationDelivery;
import com.org.dos.support.notification.model.NotificationRule;
import com.org.dos.support.notification.repository.NotificationDeliveryRepository;
import com.org.dos.support.notification.repository.NotificationRuleRepository;
import com.org.dos.support.queue.service.JobQueueService;
import com.org.dos.support.ticket.model.Ticket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * Coordinates event-driven notifications across configurable rules and delivery channels
 * (Email / Slack / Teams / Webhook), backing durable async dispatch via {@link JobQueueService}.
 * Traceability: FR-25, §3.5
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    public static final String NOTIFICATION_QUEUE = "queue:notification:dispatch";

    private final NotificationRuleRepository ruleRepository;
    private final NotificationDeliveryRepository deliveryRepository;
    private final UserRepository userRepository;
    private final List<NotificationChannel> channels;
    private final JobQueueService jobQueueService;
    private final ObjectMapper objectMapper;

    @Autowired
    public NotificationService(
            NotificationRuleRepository ruleRepository,
            NotificationDeliveryRepository deliveryRepository,
            UserRepository userRepository,
            List<NotificationChannel> channels,
            @Autowired(required = false) JobQueueService jobQueueService,
            ObjectMapper objectMapper) {
        this.ruleRepository = ruleRepository;
        this.deliveryRepository = deliveryRepository;
        this.userRepository = userRepository;
        this.channels = channels != null ? channels : List.of();
        this.jobQueueService = jobQueueService;
        this.objectMapper = objectMapper;
    }

    /**
     * Dispatches notifications for a ticket lifecycle/SLA/integration event matching active rules,
     * falling back to direct requester/assignee email delivery when no custom rule overrides exist.
     */
    @Transactional
    public void notifyTicketEvent(String eventType, Ticket ticket, String subject, String message) {
        if (eventType == null || ticket == null) {
            return;
        }
        List<NotificationRule> rules = ruleRepository.findByEventTypeAndActiveTrue(eventType);

        if (rules.isEmpty()) {
            // Sensible default notification to ticket requester email (or assignee for resolver alerts)
            String defaultRecipient = resolveDefaultRecipient(eventType, ticket);
            if (defaultRecipient != null && !defaultRecipient.isBlank()) {
                enqueueAndDeliver(ticket.getId(), ticket.getTicketNumber(), null,
                        eventType, "EMAIL", defaultRecipient, subject, message);
            }
            return;
        }

        for (NotificationRule rule : rules) {
            List<String> recipients = resolveRecipients(rule.getRecipientSpec(), ticket);
            for (String recipient : recipients) {
                enqueueAndDeliver(ticket.getId(), ticket.getTicketNumber(), rule.getId(),
                        eventType, rule.getChannel(), recipient, subject, message);
            }
        }
    }

    @Transactional
    public void notifyAdmins(String eventType, Ticket ticket, String subject, String message) {
        List<NotificationRule> rules = ruleRepository.findByEventTypeAndActiveTrue(eventType);
        if (!rules.isEmpty()) {
            notifyTicketEvent(eventType, ticket, subject, message);
            return;
        }
        List<User> admins = userRepository.findAll().stream()
                .filter(u -> u.isActive() && u.getRoles().contains(Role.ROLE_ADMINISTRATOR))
                .toList();
        for (User admin : admins) {
            if (admin.getEmail() != null && !admin.getEmail().isBlank()) {
                enqueueAndDeliver(ticket != null ? ticket.getId() : null,
                        ticket != null ? ticket.getTicketNumber() : "SYSTEM",
                        null, eventType, "EMAIL", admin.getEmail(), subject, message);
            }
        }
    }

    private void enqueueAndDeliver(
            Long ticketId,
            String ticketNumber,
            Long ruleId,
            String eventType,
            String channelType,
            String recipient,
            String subject,
            String message) {

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticketId", ticketId);
        payload.put("ticketNumber", ticketNumber);
        payload.put("ruleId", ruleId);
        payload.put("eventType", eventType);
        payload.put("channel", channelType);
        payload.put("recipient", recipient);
        payload.put("subject", subject);
        payload.put("message", message);

        if (jobQueueService != null) {
            try {
                String jobId = "job:notif:" + (ticketId != null ? ticketId : 0L) + ":" + UUID.randomUUID().toString().substring(0, 8);
                payload.put("jobId", jobId);
                jobQueueService.enqueue(NOTIFICATION_QUEUE, jobId, payload);
                return;
            } catch (Exception ex) {
                log.warn("Could not enqueue notification job, falling back to immediate delivery: {}", ex.getMessage());
            }
        }

        deliverImmediate(ticketId, ticketNumber, ruleId, eventType, channelType, recipient, subject, message);
    }

    public NotificationDelivery deliverImmediate(
            Long ticketId,
            String ticketNumber,
            Long ruleId,
            String eventType,
            String channelType,
            String recipient,
            String subject,
            String message) {

        NotificationChannel.DeliveryResult result = NotificationChannel.DeliveryResult.skipped("No matching channel");
        for (NotificationChannel channel : channels) {
            if (channel.supports(channelType)) {
                result = channel.send(new NotificationChannel.NotificationPayload(
                        ticketId, ticketNumber, eventType, recipient, subject, message, Map.of()));
                break;
            }
        }

        String serializedPayload;
        try {
            serializedPayload = objectMapper.writeValueAsString(Map.of(
                    "ticketNumber", ticketNumber != null ? ticketNumber : "",
                    "eventType", eventType,
                    "subject", subject != null ? subject : "",
                    "message", message != null ? message : ""
            ));
        } catch (Exception e) {
            serializedPayload = "{}";
        }

        NotificationDelivery delivery = new NotificationDelivery(
                ticketId,
                ruleId,
                eventType,
                channelType != null ? channelType.toUpperCase() : "EMAIL",
                recipient,
                subject,
                serializedPayload,
                result.status(),
                result.errorMessage(),
                result.delivered() ? Instant.now() : null
        );
        return deliveryRepository.save(delivery);
    }

    private String resolveDefaultRecipient(String eventType, Ticket ticket) {
        if (eventType.startsWith("SLA_") || "PENDING_REQUESTER_TIMEOUT".equals(eventType) || "TICKET_ASSIGNED".equals(eventType)) {
            if (ticket.getAssignedUser() != null && ticket.getAssignedUser().getEmail() != null) {
                return ticket.getAssignedUser().getEmail();
            }
        }
        return ticket.getRequesterEmail();
    }

    private List<String> resolveRecipients(String recipientSpec, Ticket ticket) {
        if (recipientSpec == null || recipientSpec.isBlank()) {
            return List.of();
        }
        String spec = recipientSpec.trim();
        if ("REQUESTER".equalsIgnoreCase(spec)) {
            return ticket.getRequesterEmail() != null ? List.of(ticket.getRequesterEmail()) : List.of();
        }
        if ("ASSIGNEE".equalsIgnoreCase(spec)) {
            if (ticket.getAssignedUser() != null && ticket.getAssignedUser().getEmail() != null) {
                return List.of(ticket.getAssignedUser().getEmail());
            }
            return List.of();
        }
        if ("ADMINS".equalsIgnoreCase(spec)) {
            return userRepository.findAll().stream()
                    .filter(u -> u.isActive() && u.getRoles().contains(Role.ROLE_ADMINISTRATOR))
                    .map(User::getEmail)
                    .filter(Objects::nonNull)
                    .toList();
        }
        return List.of(spec);
    }
}
