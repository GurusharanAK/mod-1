package com.org.dos.support.audit.repository;

import com.org.dos.support.audit.model.AuditChainLock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for pessimistic database-backed audit chain locking.
 * Traceability: FR-26, NFR-06, F-14
 */
@Repository
public interface AuditChainLockRepository extends JpaRepository<AuditChainLock, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT l FROM AuditChainLock l WHERE l.id = :id")
    Optional<AuditChainLock> findByIdForUpdate(@Param("id") Long id);
}

