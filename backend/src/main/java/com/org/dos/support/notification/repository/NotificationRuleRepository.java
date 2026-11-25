package com.org.dos.support.notification.repository;

import com.org.dos.support.notification.model.NotificationRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface NotificationRuleRepository extends JpaRepository<NotificationRule, Long> {

    List<NotificationRule> findByEventTypeAndActiveTrue(String eventType);

    List<NotificationRule> findByActiveTrue();
}
