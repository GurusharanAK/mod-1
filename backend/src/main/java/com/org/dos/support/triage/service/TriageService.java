package com.org.dos.support.triage.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.service.TicketService;
import com.org.dos.support.triage.client.TriageClient;
import com.org.dos.support.triage.dto.ManualTriageOverrideRequest;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.dto.TriageDetailsResponse;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.model.TicketAiOverride;
import com.org.dos.support.triage.model.TicketAiTriage;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.repository.TicketAiOverrideRepository;
import com.org.dos.support.triage.repository.TicketAiTriageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Service orchestrating AI ticket triage, autonomous confidence threshold evaluation,
 * manual triage queue routing, and human agent overrides.
 * Traceability: FR-05, FR-06, FR-07, FR-08, FR-09, FR-10, FR-29, FR-31, OQ-10
 */
@Service
public class TriageService {

    private static final Logger log = LoggerFactory.getLogger(TriageService.class);

    private final TicketRepository ticketRepository;
    private final DepartmentRepository departmentRepository;
    private final TicketAiTriageRepository triageRepository;
    private final TicketAiOverrideRepository overrideRepository;
    private final TriageClient triageClient;
    private final TicketService ticketService;
    private final ObjectMapper objectMapper;

    @Value("${dos.triage.ai.confidence-threshold:0.75}")
    private BigDecimal confidenceThreshold;

    @Value("${dos.triage.ai.prompt-version:v1.1.0}")
    private String promptVersion;

    public TriageService(
            TicketRepository ticketRepository,
            DepartmentRepository departmentRepository,
            TicketAiTriageRepository triageRepository,
            TicketAiOverrideRepository overrideRepository,
            TriageClient triageClient,
            TicketService ticketService,
            ObjectMapper objectMapper) {
        this.ticketRepository = ticketRepository;
        this.departmentRepository = departmentRepository;
        this.triageRepository = triageRepository;
        this.overrideRepository = overrideRepository;
        this.triageClient = triageClient;
        this.ticketService = ticketService;
        this.objectMapper = objectMapper;
    }

    /**
     * Executes AI triage analysis for a submitted ticket.
     * Evaluates confidence score against the threshold (FR-29):
     * - confidence >= 0.75: Auto-applies department/priority and transitions status to TRIAGED.
     * - confidence < 0.75: Routes ticket to MANUAL_TRIAGE review queue (FR-31).
     */
    @Transactional
    public TicketAiTriage processTicketTriage(Long ticketId) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        // Idempotency check: prevent duplicate triage if ticket was already processed (F-08)
        Optional<TicketAiTriage> existingTriage = triageRepository.findByTicketId(ticketId);
        if (existingTriage.isPresent()) {
            log.info("Ticket [{}] has already been triaged. Returning existing triage record.", ticket.getTicketNumber());
            return existingTriage.get();
        }
        if (ticket.getStatus() != TicketStatus.NEW) {
            log.warn("Ticket [{}] is in status {} (not NEW); skipping duplicate triage.",
                    ticket.getTicketNumber(), ticket.getStatus());
            return null;
        }

        List<Department> allowedDepartments = departmentRepository.findByIsActiveTrue();
        if (allowedDepartments.isEmpty()) {
            log.warn("No active departments found. Routing ticket [{}] to MANUAL_TRIAGE", ticket.getTicketNumber());
            ticket.setStatus(TicketStatus.MANUAL_TRIAGE);
            ticketRepository.save(ticket);
            return null;
        }

        TriageClassificationResult result;
        try {
            result = triageClient.classify(ticket, allowedDepartments);
        } catch (Exception e) {
            log.error("AI classification error for ticket [{}]: {}. Routing to MANUAL_TRIAGE",
                    ticket.getTicketNumber(), e.getMessage());
            ticket.setStatus(TicketStatus.MANUAL_TRIAGE);
            ticketRepository.save(ticket);
            return null;
        }

        Department recommendedDept = departmentRepository.findByCodeIgnoreCase(result.recommendedDepartmentCode())
                .orElse(allowedDepartments.get(0));

        boolean isHighConfidence = result.confidenceScore().compareTo(confidenceThreshold) >= 0;

        String symptomsJson = toJson(result.extractedSymptoms());
        String urgencyJson = toJson(result.urgencyIndicators());
        String keywordsJson = toJson(result.keywords());

        TicketAiTriage triage = new TicketAiTriage(
                ticket,
                result.submissionType(),
                result.category(),
                recommendedDept,
                result.recommendedPriority(),
                result.confidenceScore(),
                result.rationale(),
                symptomsJson,
                urgencyJson,
                keywordsJson,
                triageClient.getModelVersion(),
                promptVersion,
                result.rawJson(),
                isHighConfidence
        );

        triage = triageRepository.save(triage);

        if (isHighConfidence) {
            // Autonomous Application (FR-29)
            ticket.setDepartmentId(recommendedDept.getId());
            ticket.setAssignedTeam(recommendedDept.getName());
            ticket.setCategory(result.category());
            ticket.setAffectedService(result.affectedService());
            ticket.setPriority(result.recommendedPriority());
            ticket.setStatus(TicketStatus.TRIAGED);
            log.info("Auto-applied AI triage classification to ticket [{}] (Confidence: {}, Dept: {}, Priority: {})",
                    ticket.getTicketNumber(), result.confidenceScore(), recommendedDept.getCode(), result.recommendedPriority());
        } else {
            // Low Confidence Fallback -> Manual Review Queue (FR-31)
            ticket.setStatus(TicketStatus.MANUAL_TRIAGE);
            log.warn("Ticket [{}] confidence ({} < {}) is below threshold; routed to MANUAL_TRIAGE queue",
                    ticket.getTicketNumber(), result.confidenceScore(), confidenceThreshold);
        }

        ticketRepository.save(ticket);
        return triage;
    }

    /**
     * Retrieves tickets in MANUAL_TRIAGE status for human agent review (FR-31).
     */
    @Transactional(readOnly = true)
    public Page<TicketResponse> getManualTriageQueue(Pageable pageable) {
        return ticketRepository.findByStatusOrderByCreatedAtDesc(TicketStatus.MANUAL_TRIAGE, pageable)
                .map(ticketService::toResponse);
    }

    /**
     * Retrieves AI triage details and audit history for a specific ticket (FR-09, FR-10).
     */
    @Transactional(readOnly = true)
    public TriageDetailsResponse getTriageDetails(Long ticketId) {
        TicketAiTriage triage = triageRepository.findByTicketId(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "AI triage record not found for ticket: " + ticketId));

        List<TicketAiOverride> overrides = overrideRepository.findByTicketIdOrderByCreatedAtDesc(ticketId);
        return TriageDetailsResponse.fromEntity(triage, overrides);
    }

    /**
     * Records a human support agent's override of AI recommendations with mandatory justification (FR-10).
     * Transitions ticket from MANUAL_TRIAGE to TRIAGED.
     */
    @Transactional
    public TicketResponse overrideTriage(Long ticketId, ManualTriageOverrideRequest request, User agent) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        Department newDept = departmentRepository.findById(request.departmentId())
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND, "Department not found: " + request.departmentId()));

        TicketAiTriage triage = triageRepository.findByTicketId(ticketId).orElse(null);

        // Record department override if changed
        if (triage != null && !Objects.equals(triage.getRecommendedDepartment().getId(), newDept.getId())) {
            overrideRepository.save(new TicketAiOverride(
                    ticket, agent, "DEPARTMENT",
                    triage.getRecommendedDepartment().getCode(),
                    newDept.getCode(),
                    request.overrideReason()
            ));
        }

        // Record priority override if changed
        if (triage != null && triage.getRecommendedPriority() != request.priority()) {
            overrideRepository.save(new TicketAiOverride(
                    ticket, agent, "PRIORITY",
                    triage.getRecommendedPriority().name(),
                    request.priority().name(),
                    request.overrideReason()
            ));
        }

        // Apply human decisions
        ticket.setDepartmentId(newDept.getId());
        ticket.setAssignedTeam(newDept.getName());
        ticket.setPriority(request.priority());
        if (request.category() != null && !request.category().isBlank()) {
            ticket.setCategory(request.category());
        }
        if (request.affectedService() != null && !request.affectedService().isBlank()) {
            ticket.setAffectedService(request.affectedService());
        }

        ticket.setStatus(TicketStatus.TRIAGED);
        ticket = ticketRepository.save(ticket);

        log.info("Agent [{}] overrode AI triage for ticket [{}] (Dept: {}, Priority: {}). Reason: {}",
                agent.getUsername(), ticket.getTicketNumber(), newDept.getCode(), request.priority(), request.overrideReason());

        return ticketService.toResponse(ticket);
    }

    /**
     * Allows an agent to confirm the AI recommendation as-is without alterations, moving it to TRIAGED.
     */
    @Transactional
    public TicketResponse confirmAiTriage(Long ticketId, User agent) {
        Ticket ticket = ticketRepository.findById(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TICKET_NOT_FOUND, "Ticket not found: " + ticketId));

        TicketAiTriage triage = triageRepository.findByTicketId(ticketId)
                .orElseThrow(() -> new BusinessException(ErrorCode.AI_TRIAGE_FAILED, "No AI triage recommendation exists to confirm"));

        ticket.setDepartmentId(triage.getRecommendedDepartment().getId());
        ticket.setAssignedTeam(triage.getRecommendedDepartment().getName());
        ticket.setPriority(triage.getRecommendedPriority());
        ticket.setCategory(triage.getRecommendedCategory());
        ticket.setStatus(TicketStatus.TRIAGED);

        ticket = ticketRepository.save(ticket);
        log.info("Agent [{}] confirmed low-confidence AI recommendation for ticket [{}]",
                agent.getUsername(), ticket.getTicketNumber());

        return ticketService.toResponse(ticket);
    }

    private String toJson(List<String> list) {
        if (list == null || list.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(list);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }
}
