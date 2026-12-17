package com.org.dos.support.sla.service;

import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.notification.service.NotificationService;
import com.org.dos.support.sla.calculator.SlaDeadlineCalculator;
import com.org.dos.support.sla.model.BusinessCalendar;
import com.org.dos.support.sla.model.CalendarHoliday;
import com.org.dos.support.sla.model.SlaBreachEvent;
import com.org.dos.support.sla.model.SlaPolicy;
import com.org.dos.support.sla.model.SlaPolicyTarget;
import com.org.dos.support.sla.repository.BusinessCalendarRepository;
import com.org.dos.support.sla.repository.CalendarHolidayRepository;
import com.org.dos.support.sla.repository.SlaBreachEventRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.sla.repository.SlaPolicyTargetRepository;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * SLA management engine handling policy matching, business-hour deadline calculation,
 * pause/resume tracking (excluding PENDING_REQUESTER from false breach sweeps),
 * idempotent multi-threshold warning & breach events, and inline response/resolution breach checks.
 * Traceability: FR-14, FR-15, FR-16, FR-20, FR-33, FR-38, P1 §3.3
 */
@Service
public class SlaCalculationService {

    private static final Logger log = LoggerFactory.getLogger(SlaCalculationService.class);

    // Note: PENDING_REQUESTER is intentionally excluded so paused tickets are never falsely flagged as breached (FR-33)
    private static final List<TicketStatus> ACTIVE_EVALUATION_STATUSES = List.of(
            TicketStatus.SUBMITTED,
            TicketStatus.TRIAGE,
            TicketStatus.CLASSIFIED,
            TicketStatus.MANUAL_TRIAGE,
            TicketStatus.ASSIGNMENT_PENDING,
            TicketStatus.ASSIGNED,
            TicketStatus.IN_PROGRESS,
            TicketStatus.REOPENED
    );

    private final TicketRepository ticketRepository;
    private final SlaPolicyRepository slaPolicyRepository;
    private final SlaPolicyTargetRepository slaPolicyTargetRepository;
    private final CalendarHolidayRepository calendarHolidayRepository;
    private final SlaDeadlineCalculator deadlineCalculator;
    private final SlaBreachEventRepository breachEventRepository;
    private final BusinessCalendarRepository calendarRepository;
    private final AuditService auditService;
    private final NotificationService notificationService;
    private final TransactionTemplate requiresNewTxTemplate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.org.dos.support.common.metrics.SupportMetricsService metricsService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.org.dos.support.integration.jira.service.JiraService jiraService;

    public SlaCalculationService(
            TicketRepository ticketRepository,
            SlaPolicyRepository slaPolicyRepository,
            SlaPolicyTargetRepository slaPolicyTargetRepository,
            CalendarHolidayRepository calendarHolidayRepository,
            SlaDeadlineCalculator deadlineCalculator) {
        this(ticketRepository, slaPolicyRepository, slaPolicyTargetRepository, calendarHolidayRepository,
                deadlineCalculator, null, null, null, null, null);
    }

    @Autowired
    public SlaCalculationService(
            TicketRepository ticketRepository,
            SlaPolicyRepository slaPolicyRepository,
            SlaPolicyTargetRepository slaPolicyTargetRepository,
            CalendarHolidayRepository calendarHolidayRepository,
            SlaDeadlineCalculator deadlineCalculator,
            @Autowired(required = false) SlaBreachEventRepository breachEventRepository,
            @Autowired(required = false) BusinessCalendarRepository calendarRepository,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) NotificationService notificationService,
            @Autowired(required = false) PlatformTransactionManager transactionManager) {
        this.ticketRepository = ticketRepository;
        this.slaPolicyRepository = slaPolicyRepository;
        this.slaPolicyTargetRepository = slaPolicyTargetRepository;
        this.calendarHolidayRepository = calendarHolidayRepository;
        this.deadlineCalculator = deadlineCalculator;
        this.breachEventRepository = breachEventRepository;
        this.calendarRepository = calendarRepository;
        this.auditService = auditService;
        this.notificationService = notificationService;
        if (transactionManager != null) {
            this.requiresNewTxTemplate = new TransactionTemplate(transactionManager);
            this.requiresNewTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        } else {
            this.requiresNewTxTemplate = null;
        }
    }

    @Transactional
    public void applySlaToTicket(Ticket ticket) {
        applySlaToTicketIfAvailable(ticket);
    }

    /**
     * Matches an active SLA policy & target and calculates deadlines, preserving accumulated pause duration.
     * Returns {@code false} if no active policy/target matches so callers can route to MANUAL_TRIAGE.
     */
    @Transactional
    public boolean applySlaToTicketIfAvailable(Ticket ticket) {
        if (ticket.getPriority() == null) {
            return false;
        }

        SlaPolicy policy = resolvePolicy(ticket);
        if (policy == null) {
            log.warn("No active SLA policy found for ticket [{}]", ticket.getTicketNumber());
            return false;
        }

        Optional<SlaPolicyTarget> targetOpt = slaPolicyTargetRepository.findByPolicyIdAndPriority(
                policy.getId(), ticket.getPriority());
        if (targetOpt.isEmpty()) {
            log.warn("No SLA target defined for priority [{}] in policy [{}]", ticket.getPriority(), policy.getPolicyName());
            return false;
        }

        SlaPolicyTarget target = targetOpt.get();
        List<CalendarHoliday> holidays = calendarHolidayRepository.findByCalendarId(policy.getCalendar().getId());
        Instant baseTime = ticket.getCreatedAt() != null ? ticket.getCreatedAt() : Instant.now();

        Instant responseDeadline = deadlineCalculator.calculateDeadline(
                baseTime, target.getResponseTargetMinutes(), policy.getCalendar(), holidays, target.is24x7());
        Instant resolutionDeadline = deadlineCalculator.calculateDeadline(
                baseTime, target.getResolutionTargetMinutes(), policy.getCalendar(), holidays, target.is24x7());

        // Preserve any prior SLA pause duration on priority escalation / recalculation
        long pausedSeconds = ticket.getSlaPausedTotalSeconds();
        if (pausedSeconds > 0) {
            int pausedMins = (int) (pausedSeconds / 60L);
            if (pausedMins > 0) {
                if (ticket.getFirstRespondedAt() == null && responseDeadline != null) {
                    responseDeadline = deadlineCalculator.calculateDeadline(
                            responseDeadline, pausedMins, policy.getCalendar(), holidays, target.is24x7());
                }
                if (resolutionDeadline != null) {
                    resolutionDeadline = deadlineCalculator.calculateDeadline(
                            resolutionDeadline, pausedMins, policy.getCalendar(), holidays, target.is24x7());
                }
            } else if (target.is24x7()) {
                if (ticket.getFirstRespondedAt() == null && responseDeadline != null) {
                    responseDeadline = responseDeadline.plusSeconds(pausedSeconds);
                }
                if (resolutionDeadline != null) {
                    resolutionDeadline = resolutionDeadline.plusSeconds(pausedSeconds);
                }
            }
        }

        ticket.setSlaPolicyId(policy.getId());
        ticket.setResponseDeadline(responseDeadline);
        ticket.setResolutionDeadline(resolutionDeadline);

        Instant now = Instant.now();
        boolean breached = (ticket.getFirstRespondedAt() == null && responseDeadline != null && now.isAfter(responseDeadline))
                || (ticket.getResolvedAt() == null && resolutionDeadline != null && now.isAfter(resolutionDeadline));
        ticket.setSlaBreached(breached);
        ticketRepository.save(ticket);

        log.info("Applied SLA policy [{}] to ticket [{}]: Priority={}, ResponseDeadline={}, ResolutionDeadline={}",
                policy.getPolicyName(), ticket.getTicketNumber(), ticket.getPriority(), responseDeadline, resolutionDeadline);
        return true;
    }

    /**
     * Records first response timestamp and checks for inline response SLA breach immediately.
     */
    @Transactional
    public void recordFirstResponse(Ticket ticket, User responder) {
        if (ticket.getFirstRespondedAt() == null) {
            Instant now = Instant.now();
            ticket.setFirstRespondedAt(now);
            if (ticket.getResponseDeadline() != null && now.isAfter(ticket.getResponseDeadline())) {
                ticket.setSlaBreached(true);
                emitBreachEvent(ticket, "BREACH", "RESPONSE", 100, "Response SLA breached at first response");
            }
            ticketRepository.save(ticket);
            log.info("Ticket [{}] first responded at [{}] by [{}]",
                    ticket.getTicketNumber(), now, responder != null ? responder.getUsername() : "SYSTEM");
        }
    }

    /**
     * Inline evaluation when transitioning to RESOLVED (closes the 1-minute sweep gap)
     * plus calculates 5-business-day auto-closure deadline (FR-20).
     */
    @Transactional
    public Instant calculateAutoClosureDeadlineAndCheckBreach(Ticket ticket, Instant resolvedAt) {
        if (ticket.getResolutionDeadline() != null && resolvedAt.isAfter(ticket.getResolutionDeadline())) {
            ticket.setSlaBreached(true);
            emitBreachEvent(ticket, "BREACH", "RESOLUTION", 100, "Resolution SLA breached at resolution");
        }
        BusinessCalendar cal = resolveCalendar(ticket);
        List<CalendarHoliday> holidays = cal != null ? calendarHolidayRepository.findByCalendarId(cal.getId()) : List.of();
        return deadlineCalculator.addBusinessDays(resolvedAt, 5, cal, holidays);
    }

    /**
     * Resumes SLA clock after leaving PENDING_REQUESTER, shifting deadlines forward by paused business minutes.
     */
    @Transactional
    public void resumeSlaAfterRequesterReply(Ticket ticket) {
        resumeSlaAfterRequesterReply(ticket, Instant.now());
    }

    /**
     * Deterministic overload enabling exact business-hour pause/resume testing.
     */
    @Transactional
    public void resumeSlaAfterRequesterReply(Ticket ticket, Instant resumeTime) {
        Instant pausedAt = ticket.getSlaLastPausedAt();
        if (pausedAt == null) {
            ticket.setPendingRequesterSince(null);
            return;
        }
        Instant effectiveResume = resumeTime != null ? resumeTime : Instant.now();
        SlaPolicy policy = ticket.getSlaPolicyId() != null
                ? slaPolicyRepository.findById(ticket.getSlaPolicyId()).orElse(null)
                : null;
        BusinessCalendar cal = policy != null ? policy.getCalendar() : null;
        List<CalendarHoliday> holidays = cal != null ? calendarHolidayRepository.findByCalendarId(cal.getId()) : List.of();
        boolean is24x7 = false;
        if (policy != null && ticket.getPriority() != null) {
            is24x7 = slaPolicyTargetRepository.findByPolicyIdAndPriority(policy.getId(), ticket.getPriority())
                    .map(SlaPolicyTarget::is24x7).orElse(false);
        }

        long wallClockPausedSeconds = Math.max(0L, Duration.between(pausedAt, effectiveResume).toSeconds());
        long pausedBizMinutes = deadlineCalculator.calculateBusinessMinutesElapsed(pausedAt, effectiveResume, cal, holidays, is24x7);

        if (cal != null && !is24x7) {
            // Store strictly business-hour pause duration so overnight/weekend pauses add 0 business minutes (C-2)
            long effectivePausedSeconds = pausedBizMinutes * 60L;
            ticket.setSlaPausedTotalSeconds(ticket.getSlaPausedTotalSeconds() + effectivePausedSeconds);

            if (pausedBizMinutes > 0) {
                int shiftMinutes = (int) Math.min(Integer.MAX_VALUE, pausedBizMinutes);
                if (ticket.getFirstRespondedAt() == null && ticket.getResponseDeadline() != null) {
                    ticket.setResponseDeadline(deadlineCalculator.calculateDeadline(
                            ticket.getResponseDeadline(), shiftMinutes, cal, holidays, false));
                }
                if (ticket.getResolvedAt() == null && ticket.getResolutionDeadline() != null) {
                    ticket.setResolutionDeadline(deadlineCalculator.calculateDeadline(
                            ticket.getResolutionDeadline(), shiftMinutes, cal, holidays, false));
                }
            }
        } else {
            ticket.setSlaPausedTotalSeconds(ticket.getSlaPausedTotalSeconds() + wallClockPausedSeconds);
            if (wallClockPausedSeconds > 0) {
                if (ticket.getFirstRespondedAt() == null && ticket.getResponseDeadline() != null) {
                    ticket.setResponseDeadline(ticket.getResponseDeadline().plusSeconds(wallClockPausedSeconds));
                }
                if (ticket.getResolvedAt() == null && ticket.getResolutionDeadline() != null) {
                    ticket.setResolutionDeadline(ticket.getResolutionDeadline().plusSeconds(wallClockPausedSeconds));
                }
            }
        }
        ticket.setSlaLastPausedAt(null);
        ticket.setPendingRequesterSince(null);
        ticketRepository.save(ticket);
    }

    /**
     * Paginated periodic SLA sweep with per-ticket error isolation and idempotent threshold events.
     */
    public SlaSweepSummary evaluateSlaStatuses() {
        int page = 0;
        int pageSize = 100;
        int evaluated = 0;
        int newlyAtRisk = 0;
        int newlyBreached = 0;

        Page<Ticket> batch;
        do {
            batch = ticketRepository.findByStatusIn(ACTIVE_EVALUATION_STATUSES, PageRequest.of(page, pageSize));
            for (Ticket t : batch.getContent()) {
                evaluated++;
                try {
                    TicketEvalOutcome outcome = (requiresNewTxTemplate != null)
                            ? requiresNewTxTemplate.execute(status -> evaluateSingleTicket(t.getId()))
                            : evaluateSingleTicket(t.getId());
                    if (outcome != null) {
                        if (outcome.newlyAtRisk()) newlyAtRisk++;
                        if (outcome.newlyBreached()) newlyBreached++;
                    }
                } catch (Exception ex) {
                    log.warn("Isolated SLA evaluation error for ticket [{}]: {}", t.getTicketNumber(), ex.getMessage());
                }
            }
            page++;
        } while (batch.hasNext());

        return new SlaSweepSummary(evaluated, newlyAtRisk, newlyBreached);
    }

    protected TicketEvalOutcome evaluateSingleTicket(Long ticketId) {
        Ticket ticket = ticketRepository.findById(ticketId).orElse(null);
        if (ticket == null || ticket.getStatus() == TicketStatus.PENDING_REQUESTER) {
            return new TicketEvalOutcome(false, false);
        }

        Instant now = Instant.now();
        boolean wasAtRisk = ticket.isSlaAtRisk();
        boolean wasBreached = ticket.isSlaBreached();
        boolean isAtRisk = wasAtRisk;
        boolean isBreached = wasBreached;

        SlaPolicy policy = ticket.getSlaPolicyId() != null
                ? slaPolicyRepository.findById(ticket.getSlaPolicyId()).orElse(null)
                : null;
        SlaPolicyTarget target = (policy != null && ticket.getPriority() != null)
                ? slaPolicyTargetRepository.findByPolicyIdAndPriority(policy.getId(), ticket.getPriority()).orElse(null)
                : null;
        BusinessCalendar cal = policy != null ? policy.getCalendar() : null;
        List<CalendarHoliday> holidays = cal != null ? calendarHolidayRepository.findByCalendarId(cal.getId()) : List.of();
        List<Integer> thresholds = parseThresholds(target != null ? target.getWarningThresholdPcts() : "50,75,90");

        // Evaluate RESPONSE target independently
        if (ticket.getFirstRespondedAt() == null && ticket.getResponseDeadline() != null) {
            if (now.isAfter(ticket.getResponseDeadline())) {
                isBreached = true;
                emitBreachEvent(ticket, "BREACH", "RESPONSE", 100, "Response SLA deadline exceeded");
            } else {
                double pct = computeElapsedPct(ticket, now, target, cal, holidays, true);
                for (Integer threshold : thresholds) {
                    if (pct >= threshold) {
                        emitBreachEvent(ticket, "WARNING", "RESPONSE", threshold,
                                "Response SLA reached " + threshold + "%");
                        if (threshold >= 75) {
                            isAtRisk = true;
                        }
                    }
                }
            }
        }

        // Evaluate RESOLUTION target independently
        if (ticket.getResolvedAt() == null && ticket.getResolutionDeadline() != null) {
            if (now.isAfter(ticket.getResolutionDeadline())) {
                isBreached = true;
                emitBreachEvent(ticket, "BREACH", "RESOLUTION", 100, "Resolution SLA deadline exceeded");
            } else {
                double pct = computeElapsedPct(ticket, now, target, cal, holidays, false);
                for (Integer threshold : thresholds) {
                    if (pct >= threshold) {
                        emitBreachEvent(ticket, "WARNING", "RESOLUTION", threshold,
                                "Resolution SLA reached " + threshold + "%");
                        if (threshold >= 75) {
                            isAtRisk = true;
                        }
                    }
                }
            }
        }

        if (isAtRisk != wasAtRisk || isBreached != wasBreached) {
            ticket.setSlaAtRisk(isAtRisk);
            ticket.setSlaBreached(isBreached);
            ticketRepository.save(ticket);
            return new TicketEvalOutcome(isAtRisk && !wasAtRisk, isBreached && !wasBreached);
        }
        return new TicketEvalOutcome(false, false);
    }

    private double computeElapsedPct(
            Ticket ticket,
            Instant now,
            SlaPolicyTarget target,
            BusinessCalendar cal,
            List<CalendarHoliday> holidays,
            boolean isResponse) {
        if (ticket.getCreatedAt() == null) {
            return 0.0;
        }
        long pausedMinutes = ticket.getSlaPausedTotalSeconds() / 60L;
        if (target != null && cal != null) {
            long targetMinutes = isResponse ? target.getResponseTargetMinutes() : target.getResolutionTargetMinutes();
            if (targetMinutes <= 0) {
                return 0.0;
            }
            long elapsedBizMinutes = Math.max(0L,
                    deadlineCalculator.calculateBusinessMinutesElapsed(
                            ticket.getCreatedAt(), now, cal, holidays, target.is24x7()) - pausedMinutes);
            return (elapsedBizMinutes * 100.0) / targetMinutes;
        }
        Instant deadline = isResponse ? ticket.getResponseDeadline() : ticket.getResolutionDeadline();
        long totalSeconds = Duration.between(ticket.getCreatedAt(), deadline).toSeconds();
        if (totalSeconds <= 0) {
            return 100.0;
        }
        long elapsedSeconds = Math.max(0L, Duration.between(ticket.getCreatedAt(), now).toSeconds() - ticket.getSlaPausedTotalSeconds());
        return (elapsedSeconds * 100.0) / totalSeconds;
    }

    private void emitBreachEvent(Ticket ticket, String eventType, String targetType, Integer thresholdPct, String action) {
        if (breachEventRepository != null && ticket.getId() != null) {
            boolean alreadyExists = breachEventRepository
                    .existsByTicketIdAndEventTypeAndTargetTypeAndThresholdPct(
                            ticket.getId(), eventType, targetType, thresholdPct);
            if (alreadyExists) {
                return;
            }
            breachEventRepository.save(new SlaBreachEvent(
                    ticket, ticket.getSlaPolicyId(), eventType, targetType, thresholdPct, action));
        }

        if (auditService != null) {
            auditService.logEvent(
                    "TICKET",
                    ticket.getTicketNumber(),
                    "SLA_" + eventType,
                    "SYSTEM",
                    "SCHEDULER",
                    null,
                    Map.of("targetType", targetType, "thresholdPct", thresholdPct != null ? thresholdPct : 100,
                            "action", action)
            );
        }

        if (notificationService != null) {
            String notifEvent = "BREACH".equals(eventType) ? "SLA_BREACH" : "SLA_WARNING";
            notificationService.notifyTicketEvent(
                    notifEvent,
                    ticket,
                    "[" + notifEvent + "] " + ticket.getTicketNumber() + " (" + targetType + ")",
                    action + " for ticket " + ticket.getTicketNumber()
            );
        }
        if (jiraService != null) {
            try {
                String notifEvent = "BREACH".equals(eventType) ? "SLA_BREACH" : "SLA_WARNING";
                jiraService.postDeadlineNotification(
                        ticket,
                        "[" + notifEvent + "] " + action + " for ticket " + ticket.getTicketNumber()
                                + " (" + targetType + ")");
            } catch (Exception ex) {
                log.warn("Failed to post Jira SLA deadline notification for [{}]: {}",
                        ticket.getTicketNumber(), ex.getMessage());
            }
        }
        if (metricsService != null) {
            String prio = ticket.getPriority() != null ? ticket.getPriority().name() : "UNKNOWN";
            if ("BREACH".equals(eventType)) {
                metricsService.recordSlaBreach(prio, targetType);
            } else {
                metricsService.recordSlaWarning(prio, targetType);
            }
        }
    }

    private SlaPolicy resolvePolicy(Ticket ticket) {
        if (ticket.getSlaPolicyId() != null) {
            Optional<SlaPolicy> explicit = slaPolicyRepository.findById(ticket.getSlaPolicyId())
                    .filter(SlaPolicy::isActive);
            if (explicit.isPresent()) {
                return explicit.get();
            }
        }

        List<SlaPolicy> activePolicies = slaPolicyRepository.findAll().stream()
                .filter(SlaPolicy::isActive)
                .sorted(Comparator.comparingInt(SlaPolicy::getPriorityOrder).thenComparing(SlaPolicy::getId))
                .toList();

        // Match most specific policy matching departmentId and/or submissionType
        for (SlaPolicy policy : activePolicies) {
            boolean deptMatch = policy.getDepartmentId() == null
                    || Objects.equals(policy.getDepartmentId(), ticket.getDepartmentId());
            boolean typeMatch = policy.getSubmissionType() == null
                    || policy.getSubmissionType() == ticket.getSubmissionType();
            if ((policy.getDepartmentId() != null || policy.getSubmissionType() != null) && deptMatch && typeMatch) {
                return policy;
            }
        }

        return activePolicies.stream()
                .filter(SlaPolicy::isDefault)
                .findFirst()
                .orElseGet(() -> activePolicies.stream().findFirst().orElse(null));
    }

    private BusinessCalendar resolveCalendar(Ticket ticket) {
        SlaPolicy policy = ticket.getSlaPolicyId() != null
                ? slaPolicyRepository.findById(ticket.getSlaPolicyId()).orElse(null)
                : null;
        if (policy != null && policy.getCalendar() != null) {
            return policy.getCalendar();
        }
        if (calendarRepository != null) {
            return calendarRepository.findByIsDefaultTrue().orElse(null);
        }
        return null;
    }

    private List<Integer> parseThresholds(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of(50, 75, 90);
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> {
                    try {
                        return Integer.valueOf(s);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                })
                .filter(Objects::nonNull)
                .sorted()
                .toList();
    }

    public String getActiveSlaSummary() {
        List<SlaPolicy> active = slaPolicyRepository.findAll().stream()
                .filter(SlaPolicy::isActive)
                .toList();
        if (active.isEmpty()) {
            return "";
        }
        SlaPolicy policy = active.stream().filter(SlaPolicy::isDefault).findFirst().orElse(active.get(0));
        return policy.getTargets().stream()
                .sorted(Comparator.comparing(t -> t.getPriority().name()))
                .map(t -> String.format("%s: resp %dm / res %dm",
                        t.getPriority().name(), t.getResponseTargetMinutes(), t.getResolutionTargetMinutes()))
                .reduce((a, b) -> a + "; " + b)
                .orElse("");
    }

    public record TicketEvalOutcome(boolean newlyAtRisk, boolean newlyBreached) {}
    public record SlaSweepSummary(int totalEvaluated, int newlyAtRisk, int newlyBreached) {}
}
