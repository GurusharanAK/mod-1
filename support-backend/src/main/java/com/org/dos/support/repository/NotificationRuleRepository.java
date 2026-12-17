package com.org.dos.support.repository;

import com.org.dos.support.entity.NotificationRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface NotificationRuleRepository extends JpaRepository<NotificationRule, Long> {

    List<NotificationRule> findByEventTypeAndActiveTrue(String eventType);

    List<NotificationRule> findByActiveTrue();
}
