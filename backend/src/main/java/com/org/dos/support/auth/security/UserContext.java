package com.org.dos.support.auth.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Utility helper to retrieve current authenticated user details from SecurityContext.
 * Traceability: FR-03, FR-41
 */
@Component
public class UserContext {

    public Optional<UserPrincipal> getCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal principal) {
            return Optional.of(principal);
        }
        return Optional.empty();
    }

    public Long getCurrentUserId() {
        return getCurrentUser().map(UserPrincipal::getId).orElse(null);
    }

    public String getCurrentEmployeeId() {
        return getCurrentUser().map(UserPrincipal::getEmployeeId).orElse("SYSTEM");
    }

    public String getCurrentUsername() {
        return getCurrentUser().map(UserPrincipal::getUsername).orElse("SYSTEM");
    }

    public boolean hasRole(String roleName) {
        return getCurrentUser()
                .map(user -> user.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals(roleName)))
                .orElse(false);
    }
}
