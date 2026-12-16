package com.org.dos.support.integration.repository;

import com.org.dos.support.integration.model.IntegrationLink;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface IntegrationLinkRepository extends JpaRepository<IntegrationLink, Long> {
    List<IntegrationLink> findByTicketId(Long ticketId);
    Optional<IntegrationLink> findByTicketIdAndSystemType(Long ticketId, String systemType);
    Optional<IntegrationLink> findBySystemTypeAndExternalKey(String systemType, String externalKey);
    Optional<IntegrationLink> findBySystemTypeAndExternalId(String systemType, String externalId);
}
