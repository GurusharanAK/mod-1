package com.org.dos.support.sla;

import com.org.dos.support.admin.model.SystemConfiguration;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.attachment.model.AttachmentScanStatus;
import com.org.dos.support.attachment.model.TicketAttachment;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.attachment.service.StorageService;
import com.org.dos.support.audit.model.AuditChainLock;
import com.org.dos.support.audit.repository.AuditChainLockRepository;
import com.org.dos.support.audit.repository.AuditLogRepository;
import com.org.dos.support.audit.service.AuditHashChainService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.notification.repository.NotificationDeliveryRepository;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.retention.service.DataRetentionScheduler;
import com.org.dos.support.triage.repository.TicketAiOverrideRepository;
import com.org.dos.support.triage.repository.TicketAiTriageRepository;
import com.org.dos.support.sla.calculator.SlaDeadlineCalculator;
import com.org.dos.support.sla.model.BusinessCalendar;
import com.org.dos.support.sla.model.CalendarHoliday;
import com.org.dos.support.sla.model.SlaPolicy;
import com.org.dos.support.sla.model.SlaPolicyTarget;
import com.org.dos.support.sla.repository.BusinessCalendarRepository;
import com.org.dos.support.sla.repository.CalendarHolidayRepository;
import com.org.dos.support.sla.repository.SlaBreachEventRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.sla.service.SlaCalculationService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketCommentRepository;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.ticket.scheduler.AutoCloseScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies SLA business-hours + holiday calculations, pause/resume elapsed deadline shifts,
 * AutoCloseScheduler transitions, and DataRetentionScheduler attachment purging.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:p2sladb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.triage.worker.db-sweep-ms=3600000"
})
@ActiveProfiles("test")
class SlaPauseBusinessHoursAndAutoCloseTest {

    @Autowired private SlaDeadlineCalculator deadlineCalculator;
    @Autowired private SlaCalculationService slaCalculationService;
    @Autowired private AutoCloseScheduler autoCloseScheduler;
    @Autowired private DataRetentionScheduler retentionScheduler;
    @Autowired private StorageService storageService;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private TicketAttachmentRepository attachmentRepository;
    @Autowired private TicketCommentRepository commentRepository;
    @Autowired private TicketStatusHistoryRepository historyRepository;
    @Autowired private SlaBreachEventRepository breachEventRepository;
    @Autowired private SlaPolicyRepository slaPolicyRepository;
    @Autowired private BusinessCalendarRepository calendarRepository;
    @Autowired private CalendarHolidayRepository holidayRepository;
    @Autowired private SystemConfigurationRepository configRepository;
    @Autowired private DynamicConfigService dynamicConfigService;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private AuditChainLockRepository auditChainLockRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TicketAiOverrideRepository aiOverrideRepository;
    @Autowired private TicketAiTriageRepository triageRepository;
    @Autowired private TicketAssignmentHistoryRepository assignmentHistoryRepository;
    @Autowired private IntegrationLinkRepository integrationLinkRepository;
    @Autowired private FailedIntegrationRepository failedIntegrationRepository;
    @Autowired private NotificationDeliveryRepository notificationDeliveryRepository;
    @Autowired private JobQueueBackupRepository jobQueueBackupRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;

    private User requester;
    private BusinessCalendar calendar;

    @BeforeEach
    void setUp() {
        notificationDeliveryRepository.deleteAll();
        failedIntegrationRepository.deleteAll();
        integrationLinkRepository.deleteAll();
        assignmentHistoryRepository.deleteAll();
        aiOverrideRepository.deleteAll();
        triageRepository.deleteAll();
        attachmentRepository.deleteAll();
        commentRepository.deleteAll();
        historyRepository.deleteAll();
        breachEventRepository.deleteAll();
        ticketRepository.deleteAll();
        jobQueueBackupRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        slaPolicyRepository.deleteAll();
        holidayRepository.deleteAll();
        auditLogRepository.deleteAll();
        AuditChainLock lock = auditChainLockRepository.findById(1L).orElse(new AuditChainLock(1L));
        lock.setLastHash(AuditHashChainService.GENESIS_HASH);
        auditChainLockRepository.saveAndFlush(lock);
        userRepository.deleteAll();

        requester = userRepository.save(new User(
                "sla_req", "hash", "SLA-1", "SLA User", "sla@dos.local",
                "Engineering", "HQ", "Mgr", null, Set.of(Role.ROLE_REQUESTER)));

        calendar = calendarRepository.findByIsDefaultTrue()
                .orElseGet(() -> calendarRepository.save(new BusinessCalendar(
                        "Standard 9-6 UTC", "UTC", LocalTime.of(9, 0), LocalTime.of(18, 0),
                        "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY", true)));
    }

    @Test
    @DisplayName("Business hours calculator skips weekend and company holidays")
    void shouldSkipWeekendAndHolidaysInBusinessHoursCalculation() {
        // Friday 2026-11-27 17:00 UTC + 120 mins with Monday 2026-11-30 holiday -> Tuesday 2026-12-01 10:00 UTC
        CalendarHoliday holiday = new CalendarHoliday(calendar, LocalDate.of(2026, 11, 30), "Holiday");
        Instant fridayEvening = Instant.parse("2026-11-27T17:00:00Z");

        Instant deadline = deadlineCalculator.calculateDeadline(fridayEvening, 120, calendar, List.of(holiday), false);
        assertEquals(Instant.parse("2026-12-01T10:00:00Z"), deadline);

        long elapsed = deadlineCalculator.calculateBusinessMinutesElapsed(
                fridayEvening, Instant.parse("2026-12-01T10:00:00Z"), calendar, List.of(holiday), false);
        assertEquals(120L, elapsed);
    }

    @Test
    @DisplayName("Pause & resume SLA records paused seconds and advances deadlines")
    void shouldPauseAndResumeSlaAdvancingDeadlines() {
        SlaPolicy policy = new SlaPolicy("Pause Policy", "Desc", calendar, true);
        policy.addTarget(new SlaPolicyTarget(policy, TicketPriority.P2, 60, 480, "50,75,90", true));
        policy = slaPolicyRepository.save(policy);

        Ticket t = new Ticket("DOS-SLA-PAUSE-1", "Pause SLA", "Details", TicketType.BUG,
                requester, requester.getEmployeeId(), requester.getFullName(), requester.getEmail(),
                requester.getDepartment(), requester.getLocation(), requester.getManagerName());
        t.setPriority(TicketPriority.P2);
        t.setStatus(TicketStatus.IN_PROGRESS);
        t = ticketRepository.save(t);
        slaCalculationService.applySlaToTicket(t);

        Instant originalResolutionDeadline = ticketRepository.findById(t.getId()).orElseThrow().getResolutionDeadline();
        assertNotNull(originalResolutionDeadline);

        t = ticketRepository.findById(t.getId()).orElseThrow();
        t.setStatus(TicketStatus.PENDING_REQUESTER);
        t.setPendingRequesterSince(Instant.now().minusSeconds(180));
        t.setSlaLastPausedAt(Instant.now().minusSeconds(180));
        t = ticketRepository.save(t);

        slaCalculationService.resumeSlaAfterRequesterReply(t);
        Ticket resumed = ticketRepository.findById(t.getId()).orElseThrow();
        assertNull(resumed.getSlaLastPausedAt());
        assertNull(resumed.getPendingRequesterSince());
        assertTrue(resumed.getSlaPausedTotalSeconds() >= 180);
        assertTrue(resumed.getResolutionDeadline().isAfter(originalResolutionDeadline));
    }

    @Test
    @DisplayName("AutoCloseScheduler closes RESOLVED past deadline and resumes stale PENDING_REQUESTER")
    void shouldAutoCloseResolvedAndResumeStalePendingRequester() {
        Ticket resolved = new Ticket("DOS-AC-1", "Resolved old", "Details", TicketType.BUG,
                requester, "E1", "Req", "r@dos.local", "IT", "HQ", "M");
        resolved.setStatus(TicketStatus.RESOLVED);
        resolved.setAutoClosureDeadline(Instant.now().minusSeconds(60));
        resolved = ticketRepository.save(resolved);

        Ticket pending = new Ticket("DOS-AC-2", "Pending old", "Details", TicketType.REQUEST,
                requester, "E1", "Req", "r@dos.local", "IT", "HQ", "M");
        pending.setStatus(TicketStatus.PENDING_REQUESTER);
        pending.setPendingRequesterSince(Instant.now().minus(10, ChronoUnit.DAYS));
        pending.setSlaLastPausedAt(Instant.now().minus(10, ChronoUnit.DAYS));
        pending = ticketRepository.save(pending);

        int count = autoCloseScheduler.runSweep();
        assertTrue(count >= 2);

        Ticket closedAfter = ticketRepository.findById(resolved.getId()).orElseThrow();
        assertEquals(TicketStatus.CLOSED, closedAfter.getStatus());
        assertNotNull(closedAfter.getClosedAt());

        Ticket resumedAfter = ticketRepository.findById(pending.getId()).orElseThrow();
        assertEquals(TicketStatus.IN_PROGRESS, resumedAfter.getStatus());
        assertNull(resumedAfter.getPendingRequesterSince());
    }

    @Test
    @DisplayName("DataRetentionScheduler purges attachments on closed tickets older than configured retention days")
    void shouldPurgeExpiredAttachmentsOnOldClosedTickets() {
        configRepository.findByConfigKey("retention.attachment-days").ifPresentOrElse(c -> {
            c.setConfigValue("30");
            configRepository.save(c);
        }, () -> configRepository.save(new SystemConfiguration("retention.attachment-days", "30", "INTEGER", "Days", "SYSTEM")));
        dynamicConfigService.evict("retention.attachment-days");

        String storedKey = "test-retention/old-" + System.nanoTime() + ".png";
        byte[] content = new byte[]{1, 2, 3, 4};
        storageService.storeFile(storedKey, new ByteArrayInputStream(content), "image/png", content.length);
        Ticket expiredClosed = new Ticket("DOS-RET-1", "Old closed", "Details", TicketType.BUG,
                requester, "E1", "Req", "r@dos.local", "IT", "HQ", "M");
        expiredClosed.setStatus(TicketStatus.CLOSED);
        expiredClosed.setClosedAt(Instant.now().minus(45, ChronoUnit.DAYS));
        expiredClosed = ticketRepository.save(expiredClosed);

        attachmentRepository.save(new TicketAttachment(
                expiredClosed, "old.png", storedKey, "image/png", 4L, "sha", AttachmentScanStatus.CLEAN, requester));

        int purged = retentionScheduler.purgeExpiredAttachments();
        assertEquals(1, purged);
        assertTrue(attachmentRepository.findByTicketId(expiredClosed.getId()).isEmpty());
        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "RETENTION_ATTACHMENTS_PURGED".equals(a.getAction())));
    }

    @Test
    @DisplayName("M-02b: Decouples attachment-days and closed-ticket-days retention windows with REQUIRES_NEW isolation")
    void shouldDecoupleAttachmentPurgeFromClosedTicketPiiAnonymization() {
        configRepository.findByConfigKey("retention.attachment-days").ifPresentOrElse(c -> {
            c.setConfigValue("30");
            configRepository.save(c);
        }, () -> configRepository.save(new SystemConfiguration("retention.attachment-days", "30", "INTEGER", "Days", "SYSTEM")));
        configRepository.findByConfigKey("retention.closed-ticket-days").ifPresentOrElse(c -> {
            c.setConfigValue("365");
            configRepository.save(c);
        }, () -> configRepository.save(new SystemConfiguration("retention.closed-ticket-days", "365", "INTEGER", "Days", "SYSTEM")));
        dynamicConfigService.evict("retention.attachment-days");
        dynamicConfigService.evict("retention.closed-ticket-days");

        // Ticket 1: closed 45 days ago -> attachment purged, requester PII preserved
        String midKey = "test-retention/mid-" + System.nanoTime() + ".png";
        storageService.storeFile(midKey, new ByteArrayInputStream(new byte[]{1, 2}), "image/png", 2L);
        Ticket midClosed = new Ticket("DOS-RET-MID", "45d closed", "Details", TicketType.BUG,
                requester, "E1", "Alice Visible", "alice@dos.local", "IT", "HQ", "M");
        midClosed.setStatus(TicketStatus.CLOSED);
        midClosed.setClosedAt(Instant.now().minus(45, ChronoUnit.DAYS));
        midClosed = ticketRepository.save(midClosed);
        attachmentRepository.save(new TicketAttachment(
                midClosed, "mid.png", midKey, "image/png", 2L, "sha", AttachmentScanStatus.CLEAN, requester));

        // Ticket 2: closed 400 days ago -> requester PII anonymized
        Ticket oldClosed = new Ticket("DOS-RET-OLD", "400d closed", "Details", TicketType.BUG,
                requester, "E2", "Bob Sensitive", "bob@dos.local", "IT", "HQ", "M");
        oldClosed.setStatus(TicketStatus.CLOSED);
        oldClosed.setClosedAt(Instant.now().minus(400, ChronoUnit.DAYS));
        oldClosed = ticketRepository.save(oldClosed);

        int purged = retentionScheduler.purgeExpiredAttachments();
        assertEquals(1, purged);
        assertTrue(attachmentRepository.findByTicketId(midClosed.getId()).isEmpty());

        Ticket reloadedMid = ticketRepository.findById(midClosed.getId()).orElseThrow();
        assertEquals("Alice Visible", reloadedMid.getRequesterName());

        Ticket reloadedOld = ticketRepository.findById(oldClosed.getId()).orElseThrow();
        assertEquals("REDACTED", reloadedOld.getRequesterName());
        assertEquals("redacted@dos.invalid", reloadedOld.getRequesterEmail());
        assertTrue(auditLogRepository.findAll().stream()
                .anyMatch(a -> "RETENTION_PII_ANONYMIZED".equals(a.getAction())));
    }
}
