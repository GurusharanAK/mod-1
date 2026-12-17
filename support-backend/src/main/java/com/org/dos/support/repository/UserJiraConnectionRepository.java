package com.org.dos.support.repository;

import com.org.dos.support.entity.UserJiraConnection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface UserJiraConnectionRepository extends JpaRepository<UserJiraConnection, Long> {

    Optional<UserJiraConnection> findByUserId(Long userId);

    List<UserJiraConnection> findByUserIdIn(Collection<Long> userIds);

    boolean existsByUserId(Long userId);

    void deleteByUserId(Long userId);
}
