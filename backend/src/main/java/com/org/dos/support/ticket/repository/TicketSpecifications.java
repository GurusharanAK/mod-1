package com.org.dos.support.ticket.repository;

import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * JPA Specifications implementing multi-criteria ticket search (FR-35).
 * Traceability: FR-35, §3.1
 */
public final class TicketSpecifications {

    private TicketSpecifications() {}

    public record SearchCriteria(
            String ticketNumber,
            Long requesterId,
            List<TicketStatus> statuses,
            Long departmentId,
            TicketPriority priority,
            Long assigneeId,
            String slaState,
            Instant createdFrom,
            Instant createdTo,
            String keyword
    ) {}

    public static Specification<Ticket> withCriteria(SearchCriteria criteria) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (criteria.ticketNumber() != null && !criteria.ticketNumber().isBlank()) {
                predicates.add(cb.like(cb.lower(root.get("ticketNumber")),
                        "%" + criteria.ticketNumber().trim().toLowerCase() + "%"));
            }

            if (criteria.requesterId() != null) {
                predicates.add(cb.equal(root.get("requester").get("id"), criteria.requesterId()));
            }

            if (criteria.statuses() != null && !criteria.statuses().isEmpty()) {
                predicates.add(root.get("status").in(criteria.statuses()));
            }

            if (criteria.departmentId() != null) {
                predicates.add(cb.equal(root.get("departmentId"), criteria.departmentId()));
            }

            if (criteria.priority() != null) {
                predicates.add(cb.equal(root.get("priority"), criteria.priority()));
            }

            if (criteria.assigneeId() != null) {
                predicates.add(cb.equal(root.get("assignedUser").get("id"), criteria.assigneeId()));
            }

            if (criteria.slaState() != null && !criteria.slaState().isBlank()) {
                String normalized = criteria.slaState().trim().toUpperCase();
                switch (normalized) {
                    case "BREACHED" -> predicates.add(cb.isTrue(root.get("slaBreached")));
                    case "AT_RISK" -> {
                        predicates.add(cb.isTrue(root.get("slaAtRisk")));
                        predicates.add(cb.isFalse(root.get("slaBreached")));
                    }
                    case "ON_TRACK" -> {
                        predicates.add(cb.isFalse(root.get("slaAtRisk")));
                        predicates.add(cb.isFalse(root.get("slaBreached")));
                    }
                    default -> {
                        // Ignore unknown slaState filters
                    }
                }
            }

            if (criteria.createdFrom() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), criteria.createdFrom()));
            }

            if (criteria.createdTo() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), criteria.createdTo()));
            }

            if (criteria.keyword() != null && !criteria.keyword().isBlank()) {
                String pattern = "%" + criteria.keyword().trim().toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("ticketNumber")), pattern),
                        cb.like(cb.lower(root.get("title")), pattern),
                        cb.like(cb.lower(root.get("description")), pattern)
                ));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
