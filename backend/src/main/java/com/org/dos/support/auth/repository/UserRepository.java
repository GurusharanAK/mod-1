package com.org.dos.support.auth.repository;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Spring Data JPA repository for User entity.
 * Traceability: FR-39, FR-41
 */
@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByUsername(String username);

    Optional<User> findByUsernameIgnoreCase(String username);

    Optional<User> findByEmail(String email);

    Optional<User> findByEmailIgnoreCase(String email);

    Optional<User> findByEmployeeId(String employeeId);

    Optional<User> findByEmployeeIdIgnoreCase(String employeeId);

    java.util.List<User> findByFullNameIgnoreCase(String fullName);

    java.util.List<User> findByActiveTrueOrderByFullNameAsc();

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);

    boolean existsByEmailIgnoreCase(String email);

    boolean existsByEmployeeId(String employeeId);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE User u SET u.failedLoginAttempts = u.failedLoginAttempts + 1, " +
           "u.lockoutUntil = CASE WHEN (u.failedLoginAttempts + 1) >= :maxAttempts THEN :lockoutUntil ELSE u.lockoutUntil END " +
           "WHERE u.id = :userId")
    int incrementFailedLoginAttempts(@Param("userId") Long userId,
                                     @Param("maxAttempts") int maxAttempts,
                                     @Param("lockoutUntil") Instant lockoutUntil);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE User u SET u.failedLoginAttempts = 0, u.lockoutUntil = NULL WHERE u.id = :userId")
    int resetFailedLoginAttempts(@Param("userId") Long userId);

    @Query("SELECT DISTINCT u FROM User u JOIN u.roles r WHERE u.active = true " +
           "AND (UPPER(u.department) = UPPER(:deptCode) OR UPPER(u.department) = UPPER(:deptName)) " +
           "AND r = :role")
    List<User> findActiveByDepartmentAndRole(
            @Param("deptCode") String deptCode,
            @Param("deptName") String deptName,
            @Param("role") Role role);
}
