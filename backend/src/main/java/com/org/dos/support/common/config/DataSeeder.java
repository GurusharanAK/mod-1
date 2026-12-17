package com.org.dos.support.common.config;

import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.triage.model.Department;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Seeds initial users for development and testing environments.
 * Traceability: FR-42, SEC-02, SEC-04
 */
@Component
public class DataSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final UserRepository userRepository;
    private final com.org.dos.support.triage.repository.DepartmentRepository departmentRepository;
    private final com.org.dos.support.sla.repository.BusinessCalendarRepository businessCalendarRepository;
    private final com.org.dos.support.sla.repository.SlaPolicyRepository slaPolicyRepository;
    private final com.org.dos.support.sla.repository.SlaPolicyTargetRepository slaPolicyTargetRepository;
    private final com.org.dos.support.admin.repository.SystemConfigurationRepository systemConfigurationRepository;
    private final PasswordEncoder passwordEncoder;
    private final Environment environment;

    public DataSeeder(
            UserRepository userRepository,
            com.org.dos.support.triage.repository.DepartmentRepository departmentRepository,
            com.org.dos.support.sla.repository.BusinessCalendarRepository businessCalendarRepository,
            com.org.dos.support.sla.repository.SlaPolicyRepository slaPolicyRepository,
            com.org.dos.support.sla.repository.SlaPolicyTargetRepository slaPolicyTargetRepository,
            com.org.dos.support.admin.repository.SystemConfigurationRepository systemConfigurationRepository,
            PasswordEncoder passwordEncoder) {
        this(userRepository, departmentRepository, businessCalendarRepository, slaPolicyRepository,
                slaPolicyTargetRepository, systemConfigurationRepository, passwordEncoder, null);
    }

    @Autowired
    public DataSeeder(
            UserRepository userRepository,
            com.org.dos.support.triage.repository.DepartmentRepository departmentRepository,
            com.org.dos.support.sla.repository.BusinessCalendarRepository businessCalendarRepository,
            com.org.dos.support.sla.repository.SlaPolicyRepository slaPolicyRepository,
            com.org.dos.support.sla.repository.SlaPolicyTargetRepository slaPolicyTargetRepository,
            com.org.dos.support.admin.repository.SystemConfigurationRepository systemConfigurationRepository,
            PasswordEncoder passwordEncoder,
            @Autowired(required = false) Environment environment) {
        this.userRepository = userRepository;
        this.departmentRepository = departmentRepository;
        this.businessCalendarRepository = businessCalendarRepository;
        this.slaPolicyRepository = slaPolicyRepository;
        this.slaPolicyTargetRepository = slaPolicyTargetRepository;
        this.systemConfigurationRepository = systemConfigurationRepository;
        this.passwordEncoder = passwordEncoder;
        this.environment = environment;
    }

    @Override
    @Transactional
    public void run(String... args) {
        seedDepartments();
        seedSlaDefaults();
        seedConfigurations();
        seedUsers();
    }

    private void seedDepartments() {
        if (departmentRepository.count() > 0) {
            return;
        }
        log.info("Seeding initial resolver departments (FR-07, OQ-03)...");
        departmentRepository.saveAll(java.util.List.of(
                new com.org.dos.support.triage.model.Department("IT_SUPPORT", "IT Support", "Hardware, desktop, software licenses and workplace support"),
                new com.org.dos.support.triage.model.Department("DEVOPS_INFRA", "DevOps & Cloud Infrastructure", "CI/CD, Cloud, Kubernetes, Redis, and network services"),
                new com.org.dos.support.triage.model.Department("ENG_CORE", "Engineering / Platform Core", "Core applications, APIs, microservices and product bugs"),
                new com.org.dos.support.triage.model.Department("INFOSEC", "Information Security", "Security incidents, access control reviews and vulnerability remediation"),
                new com.org.dos.support.triage.model.Department("HR_OPS", "HR Operations", "Employee onboarding, HR systems, company policies and organizational queries")
        ));
        log.info("Successfully seeded 5 resolver departments.");
    }

    private void seedSlaDefaults() {
        if (businessCalendarRepository.count() > 0) {
            return;
        }
        log.info("Seeding default business calendar and SLA policies (FR-14, FR-38, OQ-02)...");
        com.org.dos.support.sla.model.BusinessCalendar standardCalendar = new com.org.dos.support.sla.model.BusinessCalendar(
                "Standard Business Calendar",
                "UTC",
                java.time.LocalTime.of(9, 0),
                java.time.LocalTime.of(18, 0),
                "MONDAY,TUESDAY,WEDNESDAY,THURSDAY,FRIDAY",
                true
        );
        standardCalendar = businessCalendarRepository.save(standardCalendar);

        com.org.dos.support.sla.model.SlaPolicy defaultPolicy = new com.org.dos.support.sla.model.SlaPolicy(
                "Standard Corporate SLA",
                "Default corporate SLA policy across all priority tiers",
                standardCalendar,
                true
        );
        defaultPolicy = slaPolicyRepository.save(defaultPolicy);

        slaPolicyTargetRepository.saveAll(java.util.List.of(
                new com.org.dos.support.sla.model.SlaPolicyTarget(defaultPolicy, com.org.dos.support.ticket.model.TicketPriority.P1, 15, 240, "50,75,90", true),
                new com.org.dos.support.sla.model.SlaPolicyTarget(defaultPolicy, com.org.dos.support.ticket.model.TicketPriority.P2, 60, 480, "50,75,90", false),
                new com.org.dos.support.sla.model.SlaPolicyTarget(defaultPolicy, com.org.dos.support.ticket.model.TicketPriority.P3, 240, 1440, "50,75,90", false),
                new com.org.dos.support.sla.model.SlaPolicyTarget(defaultPolicy, com.org.dos.support.ticket.model.TicketPriority.P4, 480, 4320, "50,75,90", false)
        ));
        log.info("Successfully seeded default business calendar and 4 SLA policy priority targets.");
    }

    private void seedConfigurations() {
        if (systemConfigurationRepository.count() == 0) {
            log.info("Seeding initial dynamic system configurations (FR-38, OQ-06, OQ-10, OQ-17)...");
            systemConfigurationRepository.saveAll(java.util.List.of(
                    new com.org.dos.support.admin.model.SystemConfiguration("attachment.max-count", "5", "INTEGER", "Maximum attachments allowed per ticket", "SYSTEM_SEED"),
                    new com.org.dos.support.admin.model.SystemConfiguration("attachment.max-size-bytes", "10485760", "INTEGER", "Maximum size per attachment (10MB)", "SYSTEM_SEED"),
                    new com.org.dos.support.admin.model.SystemConfiguration("ai.triage.confidence-threshold", "0.75", "DECIMAL", "Minimum confidence for automatic triage", "SYSTEM_SEED"),
                    new com.org.dos.support.admin.model.SystemConfiguration("retention.closed-ticket-days", "2555", "INTEGER", "Retention window for closed tickets (7 years)", "SYSTEM_SEED"),
                    new com.org.dos.support.admin.model.SystemConfiguration("retention.attachment-days", "90", "INTEGER", "Retention window for attachments post-closure", "SYSTEM_SEED"),
                    new com.org.dos.support.admin.model.SystemConfiguration("auth.max-failed-attempts", "5", "INTEGER", "Consecutive failed login attempts before lockout", "SYSTEM_SEED"),
                    new com.org.dos.support.admin.model.SystemConfiguration("auth.lockout-minutes", "15", "INTEGER", "Account lockout duration in minutes", "SYSTEM_SEED")
            ));
            log.info("Successfully seeded system runtime configurations.");
        }
        seedAiProviderConfiguration();
        seedConfigIfMissing("ai.triage.sla-doc-max-chars", "12000", "INTEGER",
                "Maximum characters from active SLA policy document injected into AI triage prompt");
        seedConfigIfMissing("jira.auto-notify-on-department-route", "true", "BOOLEAN",
                "Automatically create a Jira issue and notify linked department resolvers when a ticket is routed to a department");
        seedConfigIfMissing("jira.default-project-key", "SUP", "STRING",
                "Fallback Jira project key when a department has no specific jira_project_key configured");
    }

    private void seedAiProviderConfiguration() {
        String rawEnvProvider = environment != null ? environment.getProperty("dos.ai.provider") : null;
        String resolvedProvider = normalizeAiProvider(rawEnvProvider, "CLAUDE");

        var existingOpt = systemConfigurationRepository.findByConfigKey("ai.triage.provider");
        if (existingOpt.isEmpty()) {
            systemConfigurationRepository.save(
                    new com.org.dos.support.admin.model.SystemConfiguration(
                            "ai.triage.provider",
                            resolvedProvider,
                            "STRING",
                            "Active AI triage provider: CLAUDE or GEMINI",
                            "SYSTEM_SEED"));
            log.info("Seeded ai.triage.provider='{}' (source=dos.ai.provider/default).", resolvedProvider);
            return;
        }

        com.org.dos.support.admin.model.SystemConfiguration existing = existingOpt.get();
        if ("SYSTEM_SEED".equalsIgnoreCase(existing.getUpdatedBy())
                && rawEnvProvider != null && !rawEnvProvider.isBlank()) {
            if (!resolvedProvider.equalsIgnoreCase(existing.getConfigValue())) {
                log.info("Updating SYSTEM_SEED ai.triage.provider from '{}' to '{}' to match dos.ai.provider.",
                        existing.getConfigValue(), resolvedProvider);
                existing.setConfigValue(resolvedProvider);
                existing.setUpdatedAt(java.time.Instant.now());
                systemConfigurationRepository.save(existing);
            }
        }
    }

    private String normalizeAiProvider(String candidate, String fallback) {
        if (candidate == null || candidate.isBlank()) {
            return fallback;
        }
        String upper = candidate.trim().toUpperCase(Locale.ROOT);
        return ("GEMINI".equals(upper) || "CLAUDE".equals(upper)) ? upper : fallback;
    }

    private void seedConfigIfMissing(String key, String value, String type, String description) {
        if (systemConfigurationRepository.findByConfigKey(key).isEmpty()) {
            systemConfigurationRepository.save(
                    new com.org.dos.support.admin.model.SystemConfiguration(key, value, type, description, "SYSTEM_SEED"));
        }
    }

    private void seedUsers() {
        boolean isDev = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("dev");
        if (!isDev) {
            boolean bootstrapEnabled = environment != null
                    && Boolean.parseBoolean(environment.getProperty("dos.auth.bootstrap-admin.enabled", "false"));
            if (bootstrapEnabled) {
                String username = environment.getProperty("dos.auth.bootstrap-admin.username", "");
                String password = environment.getProperty("dos.auth.bootstrap-admin.password", "");
                if (!username.isBlank() && !password.isBlank() && userRepository.count() == 0) {
                    User bootstrapAdmin = new User(
                            username.trim(),
                            passwordEncoder.encode(password),
                            "ADMIN-001",
                            "Bootstrap Administrator",
                            username.trim() + "@dos.local",
                            "IT Operations",
                            "HQ",
                            "System",
                            null,
                            Set.of(Role.ROLE_ADMINISTRATOR)
                    );
                    userRepository.save(bootstrapAdmin);
                    log.info("Created single bootstrap administrator account '{}'.", username.trim());
                }
            } else {
                log.info("Non-dev profile active: demo persona user seeding is disabled (SEC-02).");
            }
            return;
        }

        String defaultPasswordHash = passwordEncoder.encode("Password@123");

        if (userRepository.count() > 0) {
            log.info("Users table already populated ({} users found). Skipping base persona seeding.", userRepository.count());
        } else {
            log.info("Seeding initial persona accounts for development/testing...");

            // 1. Requester (FR-01, FR-36)
            User requester = new User(
                    "requester",
                    defaultPasswordHash,
                    "EMP-001",
                    "Alice Requester",
                    "requester@dos.local",
                    "Engineering / Platform Core",
                    "Building A, 3rd Floor",
                    "John Lead",
                    "+1-555-0101",
                    Set.of(Role.ROLE_REQUESTER)
            );
            userRepository.save(requester);

            // 2. Support Agent (FR-10, FR-31)
            User agent = new User(
                    "agent",
                    defaultPasswordHash,
                    "EMP-002",
                    "Bob Support Agent",
                    "agent@dos.local",
                    "IT Support",
                    "Building B, Support Hub",
                    "Sarah Manager",
                    "+1-555-0102",
                    Set.of(Role.ROLE_SUPPORT_AGENT)
            );
            userRepository.save(agent);

            // 3. Resolver (FR-19)
            User resolver = new User(
                    "resolver",
                    defaultPasswordHash,
                    "EMP-003",
                    "Charlie Resolver",
                    "resolver@dos.local",
                    "DevOps & Cloud Infrastructure",
                    "Building C, Infra Lab",
                    "Dave Director",
                    "+1-555-0103",
                    Set.of(Role.ROLE_RESOLVER)
            );
            userRepository.save(resolver);

            // 4. Administrator (FR-38)
            User admin = new User(
                    "admin",
                    defaultPasswordHash,
                    "EMP-004",
                    "Dana Administrator",
                    "admin@dos.local",
                    "IT Operations",
                    "HQ Executive Tower",
                    "Executive Head",
                    "+1-555-0104",
                    Set.of(Role.ROLE_ADMINISTRATOR)
            );
            userRepository.save(admin);

            log.info("Successfully seeded 4 development personas: requester, agent, resolver, admin.");
        }

        seedDepartmentMockMembers(defaultPasswordHash);
    }

    private void seedDepartmentMockMembers(String defaultPasswordHash) {
        List<Department> departments = departmentRepository.findAll();
        if (departments == null || departments.isEmpty()) {
            return;
        }

        int createdCount = 0;
        for (Department dept : departments) {
            if (dept == null || dept.getCode() == null || dept.getCode().isBlank()) {
                continue;
            }
            String deptCode = dept.getCode().trim();
            for (int i = 1; i <= 5; i++) {
                String empNum = String.format("%03d", i);
                String codeNum = deptCode + empNum;
                String username = codeNum.toLowerCase(Locale.ROOT);
                String email = username + "@dos.local";

                if (userRepository.existsByUsername(username)
                        || userRepository.existsByEmail(email)
                        || userRepository.existsByEmployeeId(codeNum)) {
                    continue;
                }

                User member = new User(
                        username,
                        defaultPasswordHash,
                        codeNum,
                        codeNum,
                        email,
                        deptCode,
                        "HQ",
                        "Department Lead",
                        null,
                        Set.of(Role.ROLE_RESOLVER)
                );
                member.setActive(true);
                userRepository.save(member);
                createdCount++;
            }
        }

        if (createdCount > 0) {
            log.info("Seeded {} deterministic department mock resolver member(s) across {} department(s).",
                    createdCount, departments.size());
        }
    }
}
