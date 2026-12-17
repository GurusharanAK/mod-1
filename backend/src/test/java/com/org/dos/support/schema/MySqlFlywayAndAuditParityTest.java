package com.org.dos.support.schema;

import org.flywaydb.core.Flyway;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MySQLContainer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies Flyway migrations V1-V10 and Hibernate ddl-auto=validate schema parity against real MySQL.
 * Uses external DOS_MYSQL_TEST_URL when supplied or Testcontainers MySQL 8.4 when Docker is available.
 * Traceability: P2 §4 Verification Gate
 */
class MySqlFlywayAndAuditParityTest {

    private static final List<String> MIGRATIONS = List.of(
            "db/migration/V1__initial_schema.sql",
            "db/migration/V2__seed_initial_data.sql",
            "db/migration/V3__audit_chain_lock.sql",
            "db/migration/V4__queue_reliability_lease_and_retry.sql",
            "db/migration/V5__schema_parity_lifecycle_and_audit_fixes.sql",
            "db/migration/V6__sla_breaches_notifications_and_config_extensions.sql",
            "db/migration/V7__sla_policy_documents_and_ai_provider.sql",
            "db/migration/V8__hardening_audit_lock_and_schema_parity.sql",
            "db/migration/V9__user_jira_connections.sql",
            "db/migration/V10__department_jira_project_and_auto_notify.sql"
    );

    @Test
    @DisplayName("Flyway V1-V10 migration scripts exist cleanly on classpath")
    void shouldResolveAllFlywayMigrationScriptsOnClasspath() {
        for (String location : MIGRATIONS) {
            ClassPathResource resource = new ClassPathResource(location);
            assertTrue(resource.exists(), "Missing migration script: " + location);
        }
    }

    @Test
    @DisplayName("MySQL + Flyway V1-V10 + Hibernate ddl-auto=validate schema parity")
    void shouldValidateJpaEntitiesAgainstRealMySqlSchemaAfterFlyway() throws Exception {
        String externalUrl = System.getenv("DOS_MYSQL_TEST_URL");
        String externalUser = System.getenv("DOS_MYSQL_TEST_USER");
        if (externalUser == null || externalUser.isBlank()) {
            externalUser = System.getenv("DOS_MYSQL_TEST_USERNAME");
        }
        String externalPass = System.getenv("DOS_MYSQL_TEST_PASSWORD");

        if (externalUrl != null && !externalUrl.isBlank()) {
            runFlywayAndHibernateValidate(
                    externalUrl,
                    (externalUser != null && !externalUser.isBlank()) ? externalUser : "root",
                    externalPass != null ? externalPass : ""
            );
            return;
        }

        Assumptions.assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
                "Skipping live MySQL container parity test: Docker daemon is not available on this host"
        );

        try (MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.4")
                .withDatabaseName("dos_support_test")
                .withUsername("dos_user")
                .withPassword("dos_pass")) {
            mysql.start();
            runFlywayAndHibernateValidate(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        }
    }

    private void runFlywayAndHibernateValidate(String jdbcUrl, String username, String password) {
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl, username, password)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load();

        var result = flyway.migrate();
        assertTrue(result.migrationsExecuted >= 1, "Expected Flyway V1-V10 migrations to execute cleanly");

        Map<String, Object> settings = new HashMap<>();
        settings.put("hibernate.connection.driver_class", "com.mysql.cj.jdbc.Driver");
        settings.put("hibernate.connection.url", jdbcUrl);
        settings.put("hibernate.connection.username", username);
        settings.put("hibernate.connection.password", password);
        settings.put("hibernate.hbm2ddl.auto", "validate");

        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySettings(settings)
                .build();
        try {
            MetadataSources sources = new MetadataSources(registry);
            sources.addAnnotatedClasses(
                    com.org.dos.support.auth.model.User.class,
                    com.org.dos.support.auth.model.RefreshToken.class,
                    com.org.dos.support.audit.model.AuditLog.class,
                    com.org.dos.support.audit.model.AuditChainLock.class,
                    com.org.dos.support.ticket.model.Ticket.class,
                    com.org.dos.support.ticket.model.TicketComment.class,
                    com.org.dos.support.ticket.model.TicketStatusHistory.class,
                    com.org.dos.support.ticket.model.TicketNumberSequence.class,
                    com.org.dos.support.attachment.model.TicketAttachment.class,
                    com.org.dos.support.triage.model.Department.class,
                    com.org.dos.support.triage.model.TicketAiTriage.class,
                    com.org.dos.support.triage.model.TicketAiOverride.class,
                    com.org.dos.support.integration.model.TicketAssignmentHistory.class,
                    com.org.dos.support.sla.model.BusinessCalendar.class,
                    com.org.dos.support.sla.model.CalendarHoliday.class,
                    com.org.dos.support.sla.model.SlaPolicy.class,
                    com.org.dos.support.sla.model.SlaPolicyDocument.class,
                    com.org.dos.support.sla.model.SlaPolicyTarget.class,
                    com.org.dos.support.sla.model.SlaBreachEvent.class,
                    com.org.dos.support.admin.model.SystemConfiguration.class,
                    com.org.dos.support.admin.model.RoutingRule.class,
                    com.org.dos.support.notification.model.NotificationRule.class,
                    com.org.dos.support.notification.model.NotificationDelivery.class,
                    com.org.dos.support.queue.model.JobQueueBackup.class,
                    com.org.dos.support.integration.model.IntegrationLink.class,
                    com.org.dos.support.integration.model.ProcessedWebhookEvent.class,
                    com.org.dos.support.integration.model.FailedIntegration.class,
                    com.org.dos.support.integration.jira.model.UserJiraConnection.class
            );
            assertDoesNotThrow(() -> sources.buildMetadata().buildSessionFactory().close());
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }
}
