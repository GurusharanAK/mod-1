package com.org.dos.support.attachment.repository;

import com.org.dos.support.attachment.model.TicketAttachment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Repository for TicketAttachment entity.
 * Traceability: FR-02, NFR-01
 */
@Repository
public interface TicketAttachmentRepository extends JpaRepository<TicketAttachment, Long> {

    List<TicketAttachment> findByTicketId(Long ticketId);

    Optional<TicketAttachment> findByStorageKey(String storageKey);

    long countByTicketId(Long ticketId);
}
