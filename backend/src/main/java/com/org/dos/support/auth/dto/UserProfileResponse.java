package com.org.dos.support.auth.dto;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * User profile response DTO.
 * Traceability: FR-03, FR-39
 */
public class UserProfileResponse {

    private Long id;
    private String username;
    private String employeeId;
    private String fullName;
    private String email;
    private String department;
    private String location;
    private String managerName;
    private String contactPhone;
    private Set<String> roles;

    public UserProfileResponse() {}

    public UserProfileResponse(Long id, String username, String employeeId, String fullName, String email,
                               String department, String location, String managerName, String contactPhone, Set<String> roles) {
        this.id = id;
        this.username = username;
        this.employeeId = employeeId;
        this.fullName = fullName;
        this.email = email;
        this.department = department;
        this.location = location;
        this.managerName = managerName;
        this.contactPhone = contactPhone;
        this.roles = roles;
    }

    public static UserProfileResponse fromUser(User user) {
        Set<String> roleNames = user.getRoles().stream()
                .map(Role::name)
                .collect(Collectors.toSet());

        return new UserProfileResponse(
                user.getId(),
                user.getUsername(),
                user.getEmployeeId(),
                user.getFullName(),
                user.getEmail(),
                user.getDepartment(),
                user.getLocation(),
                user.getManagerName(),
                user.getContactPhone(),
                roleNames
        );
    }

    public Long getId() { return id; }
    public String getUsername() { return username; }
    public String getEmployeeId() { return employeeId; }
    public String getFullName() { return fullName; }
    public String getEmail() { return email; }
    public String getDepartment() { return department; }
    public String getLocation() { return location; }
    public String getManagerName() { return managerName; }
    public String getContactPhone() { return contactPhone; }
    public Set<String> getRoles() { return roles; }
}
