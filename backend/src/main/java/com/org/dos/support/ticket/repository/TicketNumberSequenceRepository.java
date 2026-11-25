package com.org.dos.support.ticket.repository;

import com.org.dos.support.ticket.model.TicketNumberSequence;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface TicketNumberSequenceRepository extends JpaRepository<TicketNumberSequence, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM TicketNumberSequence s WHERE s.seqDate = :seqDate")
    Optional<TicketNumberSequence> findForUpdateBySeqDate(@Param("seqDate") String seqDate);
}
