package com.org.dos.support.sla.repository;

import com.org.dos.support.sla.model.SlaBreachEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface SlaBreachEventRepository extends JpaRepository<SlaBreachEvent, Long> {

    boolean existsByTicketIdAndEventTypeAndTargetTypeAndThresholdPct(
            Long ticketId, String eventType, String targetType, Integer thresholdPct);

    List<SlaBreachEvent> findByTicketIdOrderByOccurredAtAsc(Long ticketId);
}
