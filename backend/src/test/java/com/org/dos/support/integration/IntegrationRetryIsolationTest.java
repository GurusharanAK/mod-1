package com.org.dos.support.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.integration.jira.client.JiraClient;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.model.FailedIntegration;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.retry.service.IntegrationRetryService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies per-item PROPAGATION_REQUIRES_NEW isolation in IntegrationRetryService.processPendingRetries().
 * Traceability: NFR-07, H-06b
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:p3retrydb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
@ActiveProfiles("test")
class IntegrationRetryIsolationTest {

    @Autowired private UserRepository userRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private FailedIntegrationRepository failedRepository;
    @Autowired private IntegrationLinkRepository linkRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private ObjectMapper objectMapper;

    private Ticket failingTicket;
    private Ticket succeedingTicket;

    @BeforeEach
    void setUp() {
        failedRepository.deleteAll();
        linkRepository.deleteAll();
        ticketRepository.deleteAll();
        userRepository.deleteAll();

        User requester = userRepository.save(new User(
                "retry-iso-req", "hash", "EMP-RI1", "Retry User", "retry@dos.local",
                "Engineering", "HQ", "Lead", "111", Set.of(Role.ROLE_REQUESTER)));

        failingTicket = new Ticket("DOS-20261125-R101", "Failing Retry", "Jira timeout",
                TicketType.BUG, requester, requester.getEmployeeId(), requester.getFullName(),
                requester.getEmail(), requester.getDepartment(), requester.getLocation(), requester.getManagerName());
        failingTicket.setStatus(TicketStatus.IN_PROGRESS);
        failingTicket = ticketRepository.save(failingTicket);

        succeedingTicket = new Ticket("DOS-20261125-R102", "Succeeding Retry", "Jira recovers",
                TicketType.BUG, requester, requester.getEmployeeId(), requester.getFullName(),
                requester.getEmail(), requester.getDepartment(), requester.getLocation(), requester.getManagerName());
        succeedingTicket.setStatus(TicketStatus.IN_PROGRESS);
        succeedingTicket = ticketRepository.save(succeedingTicket);
    }

    @Test
    @DisplayName("H-06b: Failure on one retry item commits sibling retry success in independent REQUIRES_NEW TX")
    void shouldIsolateEachRetryItemInRequiresNewTransaction() {
        FailedIntegration item1 = new FailedIntegration(failingTicket, "JIRA", "CREATE", "{\"summary\":\"F1\"}", "504 Timeout");
        item1.setNextRetryAt(Instant.now().minusSeconds(10));
        item1 = failedRepository.save(item1);

        FailedIntegration item2 = new FailedIntegration(succeedingTicket, "JIRA", "CREATE", "{\"summary\":\"S2\"}", "502 Bad Gateway");
        item2.setNextRetryAt(Instant.now().minusSeconds(10));
        item2 = failedRepository.save(item2);

        JiraClient partialMock = mock(JiraClient.class);
        when(partialMock.createIssue(any(Ticket.class), any(), any())).thenAnswer(inv -> {
            Ticket target = inv.getArgument(0);
            if (failingTicket.getId().equals(target.getId())) {
                throw new RuntimeException("Persistent Jira 503 for item 1");
            }
            return new JiraIssueResponse("10002", "DOS-10002", "https://jira.local/browse/DOS-10002", "Open");
        });

        IntegrationRetryService isolatedService = new IntegrationRetryService(
                failedRepository, partialMock, null, null,
                linkRepository, null, null, null, objectMapper);
        ReflectionTestUtils.setField(isolatedService, "transactionManager", transactionManager);

        isolatedService.processPendingRetries();

        FailedIntegration reloaded1 = failedRepository.findById(item1.getId()).orElseThrow();
        FailedIntegration reloaded2 = failedRepository.findById(item2.getId()).orElseThrow();

        assertFalse(reloaded1.isResolved());
        assertEquals(2, reloaded1.getAttemptCount());
        assertTrue(reloaded1.getErrorMessage().contains("Persistent Jira 503"));

        assertTrue(reloaded2.isResolved());
        assertNotNull(reloaded2.getResolvedAt());
        assertTrue(linkRepository.findByTicketIdAndSystemType(succeedingTicket.getId(), "JIRA").isPresent());
    }
}
