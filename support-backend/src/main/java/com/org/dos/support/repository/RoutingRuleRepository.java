package com.org.dos.support.repository;

import com.org.dos.support.entity.RoutingRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface RoutingRuleRepository extends JpaRepository<RoutingRule, Long> {

    List<RoutingRule> findByActiveTrueOrderByPriorityOrderAsc();

    List<RoutingRule> findAllByOrderByPriorityOrderAsc();
}
