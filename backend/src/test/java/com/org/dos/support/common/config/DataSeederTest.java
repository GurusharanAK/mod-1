package com.org.dos.support.common.config;

import com.org.dos.support.admin.model.SystemConfiguration;
import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.sla.repository.BusinessCalendarRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.sla.repository.SlaPolicyTargetRepository;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DataSeederTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private DepartmentRepository departmentRepository;

    @Mock
    private BusinessCalendarRepository businessCalendarRepository;

    @Mock
    private SlaPolicyRepository slaPolicyRepository;

    @Mock
    private SlaPolicyTargetRepository slaPolicyTargetRepository;

    @Mock
    private SystemConfigurationRepository systemConfigurationRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("SEC-02: DataSeeder does not seed demo users when prod profile is active")
    void testDataSeederDoesNotSeedUsersInProduction() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        when(departmentRepository.count()).thenReturn(1L);
        when(businessCalendarRepository.count()).thenReturn(1L);
        when(systemConfigurationRepository.count()).thenReturn(1L);

        DataSeeder seeder = new DataSeeder(
                userRepository,
                departmentRepository,
                businessCalendarRepository,
                slaPolicyRepository,
                slaPolicyTargetRepository,
                systemConfigurationRepository,
                passwordEncoder,
                prodEnv
        );

        seeder.run();

        // Verify users are never queried or saved in production
        verify(userRepository, never()).count();
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    @DisplayName("SEC-02: DataSeeder seeds demo users when non-prod profile is active")
    void testDataSeederSeedsUsersInNonProd() {
        MockEnvironment devEnv = new MockEnvironment();
        devEnv.setActiveProfiles("dev");

        when(departmentRepository.count()).thenReturn(1L);
        when(businessCalendarRepository.count()).thenReturn(1L);
        when(systemConfigurationRepository.count()).thenReturn(1L);
        when(userRepository.count()).thenReturn(0L);
        when(passwordEncoder.encode(anyString())).thenReturn("hashed");

        DataSeeder seeder = new DataSeeder(
                userRepository,
                departmentRepository,
                businessCalendarRepository,
                slaPolicyRepository,
                slaPolicyTargetRepository,
                systemConfigurationRepository,
                passwordEncoder,
                devEnv
        );

        seeder.run();

        // Verify 4 personas are saved
        verify(userRepository, times(4)).save(any(User.class));
    }

    @Test
    @DisplayName("Seeds 5 deterministic resolver members per department in dev profile and skips duplicates idempotently")
    void testDataSeederSeedsFiveDeterministicMembersPerDepartmentInDevIdempotently() {
        MockEnvironment devEnv = new MockEnvironment();
        devEnv.setActiveProfiles("dev");

        Department engCore = new Department("ENG_CORE", "Engineering / Platform Core", "Core APIs");
        Department infosec = new Department("INFOSEC", "Information Security", "Security ops");

        when(departmentRepository.count()).thenReturn(2L);
        when(departmentRepository.findAll()).thenReturn(List.of(engCore, infosec));
        when(businessCalendarRepository.count()).thenReturn(1L);
        when(systemConfigurationRepository.count()).thenReturn(1L);
        when(userRepository.count()).thenReturn(4L);
        when(passwordEncoder.encode("Password@123")).thenReturn("encoded-dev-pass");
        when(userRepository.existsByUsername(anyString()))
                .thenAnswer(inv -> "eng_core002".equals(inv.getArgument(0)));

        DataSeeder seeder = new DataSeeder(
                userRepository,
                departmentRepository,
                businessCalendarRepository,
                slaPolicyRepository,
                slaPolicyTargetRepository,
                systemConfigurationRepository,
                passwordEncoder,
                devEnv
        );

        seeder.run();

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository, times(9)).save(captor.capture());

        List<User> saved = captor.getAllValues();
        assertEquals(9, saved.size());
        assertFalse(saved.stream().anyMatch(u -> "eng_core002".equals(u.getUsername())));

        User first = saved.get(0);
        assertEquals("eng_core001", first.getUsername());
        assertEquals("ENG_CORE001", first.getFullName());
        assertEquals("ENG_CORE001", first.getEmployeeId());
        assertEquals("eng_core001@dos.local", first.getEmail());
        assertEquals("ENG_CORE", first.getDepartment());
        assertEquals("encoded-dev-pass", first.getPasswordHash());
        assertEquals(Set.of(Role.ROLE_RESOLVER), first.getRoles());
        assertTrue(first.isActive());

        assertTrue(saved.stream().anyMatch(u ->
                "infosec005".equals(u.getUsername())
                        && "INFOSEC005".equals(u.getFullName())
                        && "infosec005@dos.local".equals(u.getEmail())
                        && "INFOSEC".equals(u.getDepartment())));
    }

    @Test
    @DisplayName("Seeds canonical department codes aligned with V2__seed_initial_data.sql (ENG_CORE, HR_OPS)")
    void testDataSeederSeedsCanonicalDepartmentCodes() {
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        when(departmentRepository.count()).thenReturn(0L);
        when(businessCalendarRepository.count()).thenReturn(1L);
        when(systemConfigurationRepository.count()).thenReturn(1L);

        DataSeeder seeder = new DataSeeder(
                userRepository, departmentRepository, businessCalendarRepository,
                slaPolicyRepository, slaPolicyTargetRepository, systemConfigurationRepository,
                passwordEncoder, prodEnv);

        seeder.run();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Department>> deptCaptor = ArgumentCaptor.forClass(List.class);
        verify(departmentRepository).saveAll(deptCaptor.capture());

        List<String> codes = deptCaptor.getValue().stream().map(Department::getCode).toList();
        assertEquals(List.of("IT_SUPPORT", "DEVOPS_INFRA", "ENG_CORE", "INFOSEC", "HR_OPS"), codes);
    }

    @Test
    @DisplayName("Seeds ai.triage.provider from dos.ai.provider and updates SYSTEM_SEED row without overwriting admin edits")
    void testDataSeederRespectsDosAiProviderAndPreservesAdminOverride() {
        // 1. Missing row + dos.ai.provider=gemini -> inserts GEMINI with SYSTEM_SEED
        MockEnvironment geminiEnv = new MockEnvironment().withProperty("dos.ai.provider", "gemini");
        geminiEnv.setActiveProfiles("prod");
        when(departmentRepository.count()).thenReturn(1L);
        when(businessCalendarRepository.count()).thenReturn(1L);
        when(systemConfigurationRepository.count()).thenReturn(1L);
        when(systemConfigurationRepository.findByConfigKey("ai.triage.provider")).thenReturn(Optional.empty());
        when(systemConfigurationRepository.findByConfigKey("ai.triage.sla-doc-max-chars")).thenReturn(Optional.empty());

        DataSeeder seeder = new DataSeeder(
                userRepository, departmentRepository, businessCalendarRepository,
                slaPolicyRepository, slaPolicyTargetRepository, systemConfigurationRepository,
                passwordEncoder, geminiEnv);
        seeder.run();

        ArgumentCaptor<SystemConfiguration> insertCaptor = ArgumentCaptor.forClass(SystemConfiguration.class);
        verify(systemConfigurationRepository, atLeastOnce()).save(insertCaptor.capture());
        SystemConfiguration insertedProvider = insertCaptor.getAllValues().stream()
                .filter(c -> "ai.triage.provider".equals(c.getConfigKey()))
                .findFirst().orElseThrow();
        assertEquals("GEMINI", insertedProvider.getConfigValue());
        assertEquals("SYSTEM_SEED", insertedProvider.getUpdatedBy());

        // 2. Existing SYSTEM_SEED CLAUDE row + dos.ai.provider=GEMINI -> updates to GEMINI
        reset(systemConfigurationRepository);
        when(systemConfigurationRepository.count()).thenReturn(1L);
        SystemConfiguration seededClaude = new SystemConfiguration(
                "ai.triage.provider", "CLAUDE", "STRING", "Active AI triage provider", "SYSTEM_SEED");
        when(systemConfigurationRepository.findByConfigKey("ai.triage.provider")).thenReturn(Optional.of(seededClaude));
        when(systemConfigurationRepository.findByConfigKey("ai.triage.sla-doc-max-chars")).thenReturn(Optional.of(
                new SystemConfiguration("ai.triage.sla-doc-max-chars", "12000", "INTEGER", "max", "SYSTEM_SEED")));

        seeder.run();
        assertEquals("GEMINI", seededClaude.getConfigValue());
        verify(systemConfigurationRepository).save(seededClaude);

        // 3. Existing admin-edited CLAUDE row + dos.ai.provider=GEMINI -> NEVER overwritten
        reset(systemConfigurationRepository);
        when(systemConfigurationRepository.count()).thenReturn(1L);
        SystemConfiguration adminClaude = new SystemConfiguration(
                "ai.triage.provider", "CLAUDE", "STRING", "Active AI triage provider", "admin");
        when(systemConfigurationRepository.findByConfigKey("ai.triage.provider")).thenReturn(Optional.of(adminClaude));
        when(systemConfigurationRepository.findByConfigKey("ai.triage.sla-doc-max-chars")).thenReturn(Optional.of(
                new SystemConfiguration("ai.triage.sla-doc-max-chars", "12000", "INTEGER", "max", "SYSTEM_SEED")));

        seeder.run();
        assertEquals("CLAUDE", adminClaude.getConfigValue());
        verify(systemConfigurationRepository, never()).save(adminClaude);
    }
}

