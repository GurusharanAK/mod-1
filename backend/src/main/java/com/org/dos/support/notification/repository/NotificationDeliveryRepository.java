package com.org.dos.support.notification.repository;

import com.org.dos.support.notification.model.NotificationDelivery;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface NotificationDeliveryRepository extends JpaRepository<NotificationDelivery, Long> {

    List<NotificationDelivery> findByTicketIdOrderByCreatedAtDesc(Long ticketId);
}
