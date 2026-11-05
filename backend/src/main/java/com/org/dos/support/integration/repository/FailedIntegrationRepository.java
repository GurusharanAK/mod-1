package com.org.dos.support.integration.repository;

import com.org.dos.support.integration.model.FailedIntegration;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface FailedIntegrationRepository extends JpaRepository<FailedIntegration, Long> {
    List<FailedIntegration> findByIsResolvedFalseAndNextRetryAtLessThanEqual(Instant now);
    Page<FailedIntegration> findByIsResolvedFalse(Pageable pageable);
    Page<FailedIntegration> findBySystemTypeAndIsResolvedFalse(String systemType, Pageable pageable);
}
