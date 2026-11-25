package com.org.dos.support.integration.repository;

import com.org.dos.support.integration.model.FailedIntegration;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface FailedIntegrationRepository extends JpaRepository<FailedIntegration, Long> {
    @EntityGraph(attributePaths = {"ticket", "ticket.requester"})
    List<FailedIntegration> findByIsResolvedFalseAndNextRetryAtLessThanEqual(Instant now);
    @EntityGraph(attributePaths = {"ticket", "ticket.requester"})
    Optional<FailedIntegration> findWithTicketById(Long id);
    Page<FailedIntegration> findByIsResolvedFalse(Pageable pageable);
    Page<FailedIntegration> findBySystemTypeAndIsResolvedFalse(String systemType, Pageable pageable);
}
