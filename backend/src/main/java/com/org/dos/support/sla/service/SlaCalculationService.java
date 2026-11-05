package com.org.dos.support.sla.service;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.sla.calculator.SlaDeadlineCalculator;
import com.org.dos.support.sla.model.CalendarHoliday;
import com.org.dos.support.sla.model.SlaPolicy;
import com.org.dos.support.sla.model.SlaPolicyTarget;
import com.org.dos.support.sla.repository.CalendarHolidayRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.sla.repository.SlaPolicyTargetRepository;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Service managing SLA deadline calculation, first response tracking, and SLA status monitoring.
 * Traceability: FR-14, FR-15, FR-16, FR-33, FR-38
 */
@Service
public class SlaCalculationService {

    private static final Logger log = LoggerFactory.getLogger(SlaCalculationService.class);

    private static final Set<TicketStatus> ACTIVE_STATUSES = Set.of(
            TicketStatus.NEW,
            TicketStatus.TRIAGED,
            TicketStatus.MANUAL_TRIAGE,
            TicketStatus.ASSIGNED,
            TicketStatus.IN_PROGRESS,
            TicketStatus.PENDING_REQUESTER,
            TicketStatus.REOPENED
    );

    private final TicketRepository ticketRepository;
    private final SlaPolicyRepository slaPolicyRepository;
    private final SlaPolicyTargetRepository slaPolicyTargetRepository;
    private final CalendarHolidayRepository calendarHolidayRepository;
    private final SlaDeadlineCalculator deadlineCalculator;

    public SlaCalculationService(
            TicketRepository ticketRepository,
            SlaPolicyRepository slaPolicyRepository,
            SlaPolicyTargetRepository slaPolicyTargetRepository,
            CalendarHolidayRepository calendarHolidayRepository,
            SlaDeadlineCalculator deadlineCalculator) {
        this.ticketRepository = ticketRepository;
        this.slaPolicyRepository = slaPolicyRepository;
        this.slaPolicyTargetRepository = slaPolicyTargetRepository;
        this.calendarHolidayRepository = calendarHolidayRepository;
        this.deadlineCalculator = deadlineCalculator;
    }

    /**
     * Calculates and applies Response and Resolution SLA deadlines to a ticket based on priority and policy.
     * Traceability: FR-14, FR-38
     */
    @Transactional
    public void applySlaToTicket(Ticket ticket) {
        if (ticket.getPriority() == null) {
            return;
        }

        SlaPolicy policy = resolvePolicy(ticket.getSlaPolicyId());
        if (policy == null) {
            log.warn("No active SLA policy found to apply to ticket [{}]", ticket.getTicketNumber());
            return;
        }

        Optional<SlaPolicyTarget> targetOpt = slaPolicyTargetRepository.findByPolicyIdAndPriority(
                policy.getId(), ticket.getPriority()
        );

        if (targetOpt.isEmpty()) {
            log.warn("No SLA target defined for priority [{}] in policy [{}]", ticket.getPriority(), policy.getPolicyName());
            return;
        }

        SlaPolicyTarget target = targetOpt.get();
        List<CalendarHoliday> holidays = calendarHolidayRepository.findByCalendarId(policy.getCalendar().getId());
        Instant baseTime = ticket.getCreatedAt() != null ? ticket.getCreatedAt() : Instant.now();

        Instant responseDeadline = deadlineCalculator.calculateDeadline(
                baseTime,
                target.getResponseTargetMinutes(),
                policy.getCalendar(),
                holidays,
                target.is24x7()
        );

        Instant resolutionDeadline = deadlineCalculator.calculateDeadline(
                baseTime,
                target.getResolutionTargetMinutes(),
                policy.getCalendar(),
                holidays,
                target.is24x7()
        );

        ticket.setSlaPolicyId(policy.getId());
        ticket.setResponseDeadline(responseDeadline);
        ticket.setResolutionDeadline(resolutionDeadline);

        log.info("Applied SLA policy [{}] to ticket [{}]: Priority={}, ResponseDeadline={}, ResolutionDeadline={}",
                policy.getPolicyName(), ticket.getTicketNumber(), ticket.getPriority(), responseDeadline, resolutionDeadline);
    }

    /**
     * Records the first response timestamp if not already recorded.
     * Traceability: FR-14, FR-16
     */
    @Transactional
    public void recordFirstResponse(Ticket ticket, User responder) {
        if (ticket.getFirstRespondedAt() == null) {
            Instant now = Instant.now();
            ticket.setFirstRespondedAt(now);
            ticketRepository.save(ticket);
            log.info("Ticket [{}] first responded at [{}] by [{}]",
                    ticket.getTicketNumber(), now, responder != null ? responder.getUsername() : "SYSTEM");
        }
    }

    /**
     * Periodic sweep to check all active tickets for SLA risk (>=75%) and SLA breaches (deadline passed).
     * Traceability: FR-15, FR-16
     */
    @Transactional
    public SlaSweepSummary evaluateSlaStatuses() {
        List<Ticket> activeTickets = ticketRepository.findByStatusIn(ACTIVE_STATUSES);
        Instant now = Instant.now();
        int atRiskCount = 0;
        int breachedCount = 0;

        for (Ticket ticket : activeTickets) {
            boolean wasAtRisk = ticket.isSlaAtRisk();
            boolean wasBreached = ticket.isSlaBreached();
            boolean isAtRisk = wasAtRisk;
            boolean isBreached = wasBreached;

            // Compute current extra pause if in PENDING_REQUESTER (FR-33)
            long currentExtraPauseSeconds = 0;
            if (ticket.getStatus() == TicketStatus.PENDING_REQUESTER && ticket.getSlaLastPausedAt() != null) {
                currentExtraPauseSeconds = Duration.between(ticket.getSlaLastPausedAt(), now).toSeconds();
            }
            long totalPausedSeconds = ticket.getSlaPausedTotalSeconds() + currentExtraPauseSeconds;

            // 1. Evaluate Response SLA
            if (ticket.getFirstRespondedAt() == null && ticket.getResponseDeadline() != null) {
                if (now.isAfter(ticket.getResponseDeadline())) {
                    isBreached = true;
                } else if (ticket.getCreatedAt() != null) {
                    long totalSeconds = Duration.between(ticket.getCreatedAt(), ticket.getResponseDeadline()).toSeconds();
                    long elapsedSeconds = Math.max(0, Duration.between(ticket.getCreatedAt(), now).toSeconds() - totalPausedSeconds);
                    if (totalSeconds > 0 && ((double) elapsedSeconds / totalSeconds) >= 0.75) {
                        isAtRisk = true;
                    }
                }
            }

            // 2. Evaluate Resolution SLA
            if (ticket.getResolvedAt() == null && ticket.getResolutionDeadline() != null) {
                if (now.isAfter(ticket.getResolutionDeadline())) {
                    isBreached = true;
                } else if (ticket.getCreatedAt() != null) {
                    long totalSeconds = Duration.between(ticket.getCreatedAt(), ticket.getResolutionDeadline()).toSeconds();
                    long elapsedSeconds = Math.max(0, Duration.between(ticket.getCreatedAt(), now).toSeconds() - totalPausedSeconds);
                    if (totalSeconds > 0 && ((double) elapsedSeconds / totalSeconds) >= 0.75) {
                        isAtRisk = true;
                    }
                }
            }

            // Update ticket if flags changed
            if (isAtRisk != wasAtRisk || isBreached != wasBreached) {
                ticket.setSlaAtRisk(isAtRisk);
                ticket.setSlaBreached(isBreached);
                ticketRepository.save(ticket);

                if (isBreached && !wasBreached) {
                    breachedCount++;
                    log.warn("SLA BREACH flagged for ticket [{}] (Priority: {}, ResolutionDeadline: {})",
                            ticket.getTicketNumber(), ticket.getPriority(), ticket.getResolutionDeadline());
                } else if (isAtRisk && !wasAtRisk) {
                    atRiskCount++;
                    log.warn("SLA AT RISK (>=75%) flagged for ticket [{}] (Priority: {}, ResolutionDeadline: {})",
                            ticket.getTicketNumber(), ticket.getPriority(), ticket.getResolutionDeadline());
                }
            }
        }

        return new SlaSweepSummary(activeTickets.size(), atRiskCount, breachedCount);
    }

    private SlaPolicy resolvePolicy(Long policyId) {
        if (policyId != null) {
            return slaPolicyRepository.findById(policyId).orElse(null);
        }
        return slaPolicyRepository.findByIsDefaultTrue()
                .orElseGet(() -> slaPolicyRepository.findAll().stream().findFirst().orElse(null));
    }

    public record SlaSweepSummary(int totalEvaluated, int newlyAtRisk, int newlyBreached) {}
}
