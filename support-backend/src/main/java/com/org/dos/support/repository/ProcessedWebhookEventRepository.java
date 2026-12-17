package com.org.dos.support.repository;

import com.org.dos.support.entity.ProcessedWebhookEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ProcessedWebhookEventRepository extends JpaRepository<ProcessedWebhookEvent, Long> {
    boolean existsByIdempotencyKey(String idempotencyKey);
    Optional<ProcessedWebhookEvent> findByIdempotencyKey(String idempotencyKey);
}
