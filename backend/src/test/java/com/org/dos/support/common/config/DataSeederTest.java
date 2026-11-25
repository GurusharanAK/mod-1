package com.org.dos.support.common.config;

import com.org.dos.support.admin.repository.SystemConfigurationRepository;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.sla.repository.BusinessCalendarRepository;
import com.org.dos.support.sla.repository.SlaPolicyRepository;
import com.org.dos.support.sla.repository.SlaPolicyTargetRepository;
import com.org.dos.support.triage.repository.DepartmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.mockito.ArgumentMatchers.any;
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
}

