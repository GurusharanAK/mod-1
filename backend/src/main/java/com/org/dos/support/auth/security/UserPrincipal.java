package com.org.dos.support.auth.security;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Spring Security UserDetails adapter carrying employee metadata and roles.
 * Traceability: FR-03, FR-39, FR-41
 */
public class UserPrincipal implements UserDetails {

    private final Long id;
    private final String username;
    private final String password;
    private final String employeeId;
    private final String fullName;
    private final String email;
    private final String department;
    private final String location;
    private final boolean active;
    private final boolean locked;
    private final java.time.Instant tokenRevokedBefore;
    private final Collection<? extends GrantedAuthority> authorities;

    public UserPrincipal(Long id, String username, String password, String employeeId, String fullName,
                         String email, String department, String location, boolean active, boolean locked,
                         Collection<? extends GrantedAuthority> authorities) {
        this(id, username, password, employeeId, fullName, email, department, location, active, locked, null, authorities);
    }

    public UserPrincipal(Long id, String username, String password, String employeeId, String fullName,
                         String email, String department, String location, boolean active, boolean locked,
                         java.time.Instant tokenRevokedBefore, Collection<? extends GrantedAuthority> authorities) {
        this.id = id;
        this.username = username;
        this.password = password;
        this.employeeId = employeeId;
        this.fullName = fullName;
        this.email = email;
        this.department = department;
        this.location = location;
        this.active = active;
        this.locked = locked;
        this.tokenRevokedBefore = tokenRevokedBefore;
        this.authorities = authorities;
    }

    public static UserPrincipal fromUser(User user) {
        Set<SimpleGrantedAuthority> authorities = user.getRoles().stream()
                .map(role -> new SimpleGrantedAuthority(role.name()))
                .collect(Collectors.toSet());

        return new UserPrincipal(
                user.getId(),
                user.getUsername(),
                user.getPasswordHash(),
                user.getEmployeeId(),
                user.getFullName(),
                user.getEmail(),
                user.getDepartment(),
                user.getLocation(),
                user.isActive(),
                user.isLocked(),
                user.getTokenRevokedBefore(),
                authorities
        );
    }

    public Long getId() { return id; }
    public java.time.Instant getTokenRevokedBefore() { return tokenRevokedBefore; }
    public String getEmployeeId() { return employeeId; }
    public String getFullName() { return fullName; }
    public String getEmail() { return email; }
    public String getDepartment() { return department; }
    public String getLocation() { return location; }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() { return authorities; }

    @Override
    public String getPassword() { return password; }

    @Override
    public String getUsername() { return username; }

    @Override
    public boolean isAccountNonExpired() { return true; }

    @Override
    public boolean isAccountNonLocked() { return !locked; }

    @Override
    public boolean isCredentialsNonExpired() { return true; }

    @Override
    public boolean isEnabled() { return active; }
}
