package com.org.dos.support.notification.channel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/**
 * SMTP email delivery channel backed by Spring {@link JavaMailSender}.
 * Gracefully records SKIPPED when SMTP is unconfigured so local/test flows remain non-blocking.
 * Traceability: FR-25, §3.5
 */
@Component
public class EmailNotificationChannel implements NotificationChannel {

    private static final Logger log = LoggerFactory.getLogger(EmailNotificationChannel.class);

    private final JavaMailSender mailSender;
    private final String fromAddress;

    @Autowired
    public EmailNotificationChannel(
            @Autowired(required = false) JavaMailSender mailSender,
            @Value("${dos.notifications.mail-from:noreply@dos.local}") String fromAddress) {
        this.mailSender = mailSender;
        this.fromAddress = fromAddress;
    }

    @Override
    public String channelName() {
        return "EMAIL";
    }

    @Override
    public boolean supports(String channelType) {
        return "EMAIL".equalsIgnoreCase(channelType);
    }

    @Override
    public DeliveryResult send(NotificationPayload payload) {
        if (payload.recipient() == null || !payload.recipient().contains("@")) {
            return DeliveryResult.skipped("Invalid or empty email recipient");
        }
        if (mailSender == null || (mailSender instanceof JavaMailSenderImpl impl
                && (impl.getHost() == null || impl.getHost().isBlank()))) {
            log.debug("JavaMailSender unconfigured; skipped email [{}] to [{}]",
                    payload.subject(), payload.recipient());
            return DeliveryResult.skipped("SMTP host not configured");
        }
        try {
            SimpleMailMessage mail = new SimpleMailMessage();
            mail.setFrom(fromAddress);
            mail.setTo(payload.recipient());
            mail.setSubject(payload.subject());
            mail.setText(payload.message());
            mailSender.send(mail);
            log.info("Sent EMAIL notification [{}] for ticket [{}] to [{}]",
                    payload.eventType(), payload.ticketNumber(), payload.recipient());
            return DeliveryResult.sent();
        } catch (MailException ex) {
            log.warn("Failed to send email notification to [{}]: {}", payload.recipient(), ex.getMessage());
            return DeliveryResult.failed(ex.getMessage());
        }
    }
}
