package com.org.dos.support.notification;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.notification.repository.NotificationDeliveryRepository;
import com.org.dos.support.notification.service.NotificationDispatchWorker;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.queue.model.JobQueueBackup;
import com.org.dos.support.queue.model.JobStatus;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies durable async notification enqueuing and NotificationDispatchWorker delivery.
 * Traceability: FR-25, NFR-16, C-08
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:p3notifdb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.notification.worker.db-sweep-ms=3600000"
})
@ActiveProfiles("test")
class NotificationDispatchWorkerTest {

    @Autowired private NotificationService notificationService;
    @Autowired private NotificationDispatchWorker notificationDispatchWorker;
    @Autowired private NotificationDeliveryRepository deliveryRepository;
    @Autowired private JobQueueBackupRepository jobQueueBackupRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private UserRepository userRepository;

    private User requester;
    private Ticket ticket;

    @BeforeEach
    void setUp() {
        deliveryRepository.deleteAll();
        jobQueueBackupRepository.deleteAll();
        ticketRepository.deleteAll();
        userRepository.deleteAll();

        requester = userRepository.save(new User(
                "notif-req", "hash", "EMP-N1", "Notif User", "notif@dos.local",
                "Engineering", "HQ", "Lead", "111", Set.of(Role.ROLE_REQUESTER)));

        ticket = ticketRepository.save(new Ticket(
                "DOS-20261125-N001", "Notification Queue Check", "Verify async delivery",
                TicketType.BUG, requester, requester.getEmployeeId(), requester.getFullName(),
                requester.getEmail(), requester.getDepartment(), requester.getLocation(), requester.getManagerName()));
    }

    @Test
    @DisplayName("FR-25 / C-08: NotificationService enqueues async job and NotificationDispatchWorker delivers it")
    void shouldEnqueueAndDeliverNotificationsAsynchronously() {
        notificationService.notifyTicketEvent(
                "TICKET_CREATED",
                ticket,
                "Ticket Created",
                "Your ticket has been registered"
        );

        // Delivery is deferred to NotificationDispatchWorker rather than performed synchronously in caller thread
        assertTrue(deliveryRepository.findByTicketIdOrderByCreatedAtDesc(ticket.getId()).isEmpty());

        List<JobQueueBackup> pending = jobQueueBackupRepository.findAll().stream()
                .filter(j -> NotificationService.NOTIFICATION_QUEUE.equals(j.getQueueName()))
                .toList();
        assertEquals(1, pending.size());
        assertEquals(JobStatus.PENDING, pending.get(0).getStatus());

        notificationDispatchWorker.sweepPendingJobs();

        var deliveries = deliveryRepository.findByTicketIdOrderByCreatedAtDesc(ticket.getId());
        assertEquals(1, deliveries.size());
        assertEquals("TICKET_CREATED", deliveries.get(0).getEventType());
        assertEquals("notif@dos.local", deliveries.get(0).getRecipient());

        JobQueueBackup completed = jobQueueBackupRepository.findByJobId(pending.get(0).getJobId()).orElseThrow();
        assertEquals(JobStatus.COMPLETED, completed.getStatus());
    }
}
