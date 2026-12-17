package com.org.dos.support.admin.service;

import com.org.dos.support.admin.dto.AdminMemberResponse;
import com.org.dos.support.admin.dto.CreateMemberRequest;
import com.org.dos.support.admin.dto.CreateMemberResponse;
import com.org.dos.support.admin.dto.UpdateMemberRolesRequest;
import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.auth.service.AuthService;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.jira.model.UserJiraConnection;
import com.org.dos.support.integration.jira.repository.UserJiraConnectionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Service handling administrative member listing, onboarding, and RBAC role updates.
 * Traceability: FR-38, FR-41, NFR-17
 */
@Service
public class AdminUserService {

    private static final Logger log = LoggerFactory.getLogger(AdminUserService.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String LOWER = "abcdefghijkmnopqrstuvwxyz";
    private static final String DIGITS = "23456789";
    private static final String SPECIAL = "!@#$%^&*()-_=+";
    private static final String ALL_PASSWORD_CHARS = UPPER + LOWER + DIGITS + SPECIAL;
    private static final int TEMP_PASSWORD_LENGTH = 14;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthService authService;
    private final AuditService auditService;

    @Autowired(required = false)
    private UserJiraConnectionRepository userJiraConnectionRepository;

    @Autowired
    public AdminUserService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            AuthService authService,
            @Autowired(required = false) AuditService auditService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.authService = authService;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<AdminMemberResponse> listMembers(String keyword) {
        List<User> users = userRepository.findAll(Sort.by(Sort.Direction.ASC, "id"));
        String normalizedKeyword = (keyword != null && !keyword.isBlank())
                ? keyword.trim().toLowerCase(Locale.ROOT)
                : null;

        List<User> filtered = users.stream()
                .filter(user -> matchesKeyword(user, normalizedKeyword))
                .toList();

        Map<Long, UserJiraConnection> jiraByUserId = Map.of();
        if (userJiraConnectionRepository != null && !filtered.isEmpty()) {
            List<Long> userIds = filtered.stream().map(User::getId).toList();
            jiraByUserId = userJiraConnectionRepository.findByUserIdIn(userIds).stream()
                    .collect(Collectors.toMap(UserJiraConnection::getUserId, c -> c, (a, b) -> a));
        }

        final Map<Long, UserJiraConnection> finalJiraMap = jiraByUserId;
        return filtered.stream()
                .map(user -> toResponse(user, finalJiraMap.get(user.getId())))
                .toList();
    }

    @Transactional
    public CreateMemberResponse createMember(CreateMemberRequest request, UserPrincipal actor) {
        String trimmedName = request.name() != null ? request.name().trim() : "";
        String normalizedEmail = request.email() != null ? request.email().trim().toLowerCase(Locale.ROOT) : "";

        if (trimmedName.isBlank() || normalizedEmail.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Name and email are required");
        }
        if (normalizedEmail.length() > 150) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Email cannot exceed 150 characters");
        }

        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new BusinessException(ErrorCode.DATA_CONFLICT, "A member with this email already exists");
        }

        Set<Role> normalizedRoles = parseAndNormalizeRoles(request.roles());
        String username = deriveUniqueUsername(normalizedEmail);
        String employeeId = generateUniqueEmployeeId();
        String department = (request.department() != null && !request.department().isBlank())
                ? request.department().trim()
                : "General";
        String temporaryPassword = generateTemporaryPassword();

        User member = new User(
                username,
                passwordEncoder.encode(temporaryPassword),
                employeeId,
                trimmedName,
                normalizedEmail,
                department,
                "Remote",
                null,
                null,
                new HashSet<>(normalizedRoles)
        );
        member.setActive(true);

        User saved = userRepository.saveAndFlush(member);

        String actorUsername = actor != null ? actor.getUsername() : "SYSTEM";
        if (auditService != null) {
            auditService.logEvent(
                    "USER",
                    String.valueOf(saved.getId()),
                    "USER_CREATED",
                    actorUsername,
                    "USER",
                    "ROLE_ADMINISTRATOR",
                    Map.of(
                            "email", saved.getEmail(),
                            "fullName", saved.getFullName(),
                            "roles", toSortedRoleNames(saved.getRoles()),
                            "department", saved.getDepartment()
                    )
            );
        }

        log.info("Created new member account [id={}, username={}, employeeId={}] by admin [{}]",
                saved.getId(), saved.getUsername(), saved.getEmployeeId(), actorUsername);

        return new CreateMemberResponse(toResponse(saved), temporaryPassword);
    }

    @Transactional
    public AdminMemberResponse updateMemberRoles(Long userId, UpdateMemberRolesRequest request, UserPrincipal actor) {
        User targetUser = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found: " + userId));

        Set<Role> newRoles = parseAndNormalizeRoles(request.roles());

        if (actor != null && Objects.equals(targetUser.getId(), actor.getId())
                && !newRoles.contains(Role.ROLE_ADMINISTRATOR)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "Administrators cannot remove their own ADMINISTRATOR role");
        }

        List<String> previousRoles = toSortedRoleNames(targetUser.getRoles());
        targetUser.setRoles(new HashSet<>(newRoles));
        User saved = userRepository.saveAndFlush(targetUser);

        String actorUsername = actor != null ? actor.getUsername() : "SYSTEM";
        authService.revokeUserTokens(saved.getId(), actorUsername);

        if (auditService != null) {
            auditService.logEvent(
                    "USER",
                    String.valueOf(saved.getId()),
                    "USER_ROLES_UPDATED",
                    actorUsername,
                    "USER",
                    "ROLE_ADMINISTRATOR",
                    Map.of(
                            "previousRoles", previousRoles,
                            "newRoles", toSortedRoleNames(saved.getRoles())
                    )
            );
        }

        log.info("Updated roles for member [id={}, username={}] from {} to {} by admin [{}]",
                saved.getId(), saved.getUsername(), previousRoles, toSortedRoleNames(saved.getRoles()), actorUsername);

        return toResponse(saved);
    }

    private boolean matchesKeyword(User user, String keyword) {
        if (keyword == null) {
            return true;
        }
        return containsIgnoreCase(user.getFullName(), keyword)
                || containsIgnoreCase(user.getEmail(), keyword)
                || containsIgnoreCase(user.getUsername(), keyword)
                || containsIgnoreCase(user.getEmployeeId(), keyword);
    }

    private boolean containsIgnoreCase(String value, String lowerKeyword) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }

    private Set<Role> parseAndNormalizeRoles(Set<String> rawRoles) {
        if (rawRoles == null || rawRoles.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "At least one role must be assigned");
        }

        Set<Role> normalized = new HashSet<>();
        for (String rawRole : rawRoles) {
            if (rawRole == null || rawRole.isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Role values must not be blank");
            }
            String candidate = rawRole.trim().toUpperCase(Locale.ROOT);
            if (!candidate.startsWith("ROLE_")) {
                candidate = "ROLE_" + candidate;
            }
            try {
                normalized.add(Role.valueOf(candidate));
            } catch (IllegalArgumentException ex) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Unsupported role: " + rawRole.trim());
            }
        }
        return normalized;
    }

    private String deriveUniqueUsername(String normalizedEmail) {
        int atIdx = normalizedEmail.indexOf('@');
        String rawLocal = atIdx > 0 ? normalizedEmail.substring(0, atIdx) : normalizedEmail;
        String base = rawLocal.replaceAll("[^a-z0-9._-]", "");
        if (base.isBlank()) {
            base = "member";
        }
        if (base.length() > 90) {
            base = base.substring(0, 90);
        }

        String candidate = base;
        int attempts = 0;
        while (userRepository.existsByUsername(candidate)) {
            if (++attempts > 20) {
                throw new BusinessException(ErrorCode.DATA_CONFLICT, "Unable to allocate unique username for member");
            }
            candidate = base + "-" + randomHex(4).toLowerCase(Locale.ROOT);
        }
        return candidate;
    }

    private String generateUniqueEmployeeId() {
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate = "EMP-" + randomHex(8);
            if (!userRepository.existsByEmployeeId(candidate)) {
                return candidate;
            }
        }
        throw new BusinessException(ErrorCode.DATA_CONFLICT, "Unable to allocate unique employee ID");
    }

    private String randomHex(int chars) {
        StringBuilder sb = new StringBuilder(chars);
        for (int i = 0; i < chars; i++) {
            sb.append(Integer.toHexString(SECURE_RANDOM.nextInt(16)).toUpperCase(Locale.ROOT));
        }
        return sb.toString();
    }

    private String generateTemporaryPassword() {
        List<Character> chars = new ArrayList<>(TEMP_PASSWORD_LENGTH);
        chars.add(UPPER.charAt(SECURE_RANDOM.nextInt(UPPER.length())));
        chars.add(LOWER.charAt(SECURE_RANDOM.nextInt(LOWER.length())));
        chars.add(DIGITS.charAt(SECURE_RANDOM.nextInt(DIGITS.length())));
        chars.add(SPECIAL.charAt(SECURE_RANDOM.nextInt(SPECIAL.length())));

        while (chars.size() < TEMP_PASSWORD_LENGTH) {
            chars.add(ALL_PASSWORD_CHARS.charAt(SECURE_RANDOM.nextInt(ALL_PASSWORD_CHARS.length())));
        }

        // Fisher-Yates shuffle using SecureRandom
        for (int i = chars.size() - 1; i > 0; i--) {
            int j = SECURE_RANDOM.nextInt(i + 1);
            Character tmp = chars.get(i);
            chars.set(i, chars.get(j));
            chars.set(j, tmp);
        }

        StringBuilder sb = new StringBuilder(TEMP_PASSWORD_LENGTH);
        for (Character c : chars) {
            sb.append(c);
        }
        return sb.toString();
    }

    private List<String> toSortedRoleNames(Set<Role> roles) {
        return roles.stream()
                .map(Role::name)
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    private AdminMemberResponse toResponse(User user) {
        UserJiraConnection conn = userJiraConnectionRepository != null && user.getId() != null
                ? userJiraConnectionRepository.findByUserId(user.getId()).orElse(null)
                : null;
        return toResponse(user, conn);
    }

    private AdminMemberResponse toResponse(User user, UserJiraConnection jiraConn) {
        Set<String> sortedRoles = user.getRoles().stream()
                .map(Role::name)
                .sorted(Comparator.naturalOrder())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return new AdminMemberResponse(
                user.getId(),
                user.getUsername(),
                user.getFullName(),
                user.getEmail(),
                user.getEmployeeId(),
                user.getDepartment(),
                sortedRoles,
                user.isActive(),
                user.isLocked(),
                user.getCreatedAt(),
                jiraConn != null,
                jiraConn != null ? jiraConn.getJiraEmail() : null
        );
    }
}
