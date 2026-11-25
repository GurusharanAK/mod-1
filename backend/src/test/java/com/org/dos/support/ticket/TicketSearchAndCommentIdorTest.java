package com.org.dos.support.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.org.dos.support.attachment.repository.TicketAttachmentRepository;
import com.org.dos.support.auth.model.Role;
import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.RefreshTokenRepository;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.JwtTokenProvider;
import com.org.dos.support.integration.repository.FailedIntegrationRepository;
import com.org.dos.support.integration.repository.IntegrationLinkRepository;
import com.org.dos.support.integration.repository.TicketAssignmentHistoryRepository;
import com.org.dos.support.notification.repository.NotificationDeliveryRepository;
import com.org.dos.support.queue.repository.JobQueueBackupRepository;
import com.org.dos.support.sla.repository.SlaBreachEventRepository;
import com.org.dos.support.ticket.dto.TicketCommentRequest;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.ticket.repository.TicketCommentRepository;
import com.org.dos.support.ticket.repository.TicketRepository;
import com.org.dos.support.ticket.repository.TicketStatusHistoryRepository;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.repository.DepartmentRepository;
import com.org.dos.support.triage.repository.TicketAiOverrideRepository;
import com.org.dos.support.triage.repository.TicketAiTriageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Set;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies FR-35 multi-criteria ticket search filters, /my scoping, requester IDOR enforcement,
 * and FR-36 internal comment filtering across roles.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:p2searchdb;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "dos.triage.worker.db-sweep-ms=3600000"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TicketSearchAndCommentIdorTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private TicketRepository ticketRepository;
    @Autowired private TicketCommentRepository commentRepository;
    @Autowired private TicketStatusHistoryRepository historyRepository;
    @Autowired private TicketAttachmentRepository attachmentRepository;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private TicketAiOverrideRepository aiOverrideRepository;
    @Autowired private TicketAiTriageRepository triageRepository;
    @Autowired private TicketAssignmentHistoryRepository assignmentHistoryRepository;
    @Autowired private IntegrationLinkRepository integrationLinkRepository;
    @Autowired private FailedIntegrationRepository failedIntegrationRepository;
    @Autowired private NotificationDeliveryRepository notificationDeliveryRepository;
    @Autowired private SlaBreachEventRepository breachEventRepository;
    @Autowired private JobQueueBackupRepository jobQueueBackupRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;

    private User reqAlice;
    private User reqBob;
    private User resolver;
    private Department sreDept;
    private Department billingDept;
    private String aliceToken;
    private String bobToken;
    private String resolverToken;
    private Ticket aliceTicket;
    private Ticket bobTicket;

    @BeforeEach
    void setUp() {
        notificationDeliveryRepository.deleteAll();
        failedIntegrationRepository.deleteAll();
        integrationLinkRepository.deleteAll();
        assignmentHistoryRepository.deleteAll();
        aiOverrideRepository.deleteAll();
        triageRepository.deleteAll();
        breachEventRepository.deleteAll();
        attachmentRepository.deleteAll();
        commentRepository.deleteAll();
        historyRepository.deleteAll();
        ticketRepository.deleteAll();
        jobQueueBackupRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();

        reqAlice = userRepository.save(new User(
                "alice_p2", "hash", "A-1", "Alice", "alice@dos.local",
                "Ops", "NYC", "Mgr", "+1-555-0001", Set.of(Role.ROLE_REQUESTER)));
        reqBob = userRepository.save(new User(
                "bob_p2", "hash", "B-1", "Bob", "bob@dos.local",
                "Sales", "LDN", "Mgr", "+1-555-0002", Set.of(Role.ROLE_REQUESTER)));
        resolver = userRepository.save(new User(
                "res_p2", "hash", "R-1", "Resolver", "res@dos.local",
                "SRE", "HQ", "VP", "+1-555-0003", Set.of(Role.ROLE_RESOLVER)));

        aliceToken = "Bearer " + jwtTokenProvider.generateAccessToken(reqAlice);
        bobToken = "Bearer " + jwtTokenProvider.generateAccessToken(reqBob);
        resolverToken = "Bearer " + jwtTokenProvider.generateAccessToken(resolver);

        sreDept = departmentRepository.findByCodeIgnoreCase("SRE_TEST")
                .orElseGet(() -> departmentRepository.save(new Department("SRE_TEST", "SRE", "SRE")));
        billingDept = departmentRepository.findByCodeIgnoreCase("BILL_TEST")
                .orElseGet(() -> departmentRepository.save(new Department("BILL_TEST", "Billing", "Billing")));

        aliceTicket = new Ticket("DOS-P2-1001", "Kafka lag spike on checkout", "Consumer group stalled",
                TicketType.INCIDENT, reqAlice, "A-1", "Alice", "alice@dos.local", "Ops", "NYC", "Mgr");
        aliceTicket.setPriority(TicketPriority.P1);
        aliceTicket.setStatus(TicketStatus.IN_PROGRESS);
        aliceTicket.setDepartmentId(sreDept.getId());
        aliceTicket.setAssignedUser(resolver);
        aliceTicket.setSlaAtRisk(true);
        aliceTicket = ticketRepository.save(aliceTicket);

        bobTicket = new Ticket("DOS-P2-2002", "Invoice export timeout", "PDF timeout on 10k rows",
                TicketType.BUG, reqBob, "B-1", "Bob", "bob@dos.local", "Sales", "LDN", "Mgr");
        bobTicket.setPriority(TicketPriority.P3);
        bobTicket.setStatus(TicketStatus.SUBMITTED);
        bobTicket.setDepartmentId(billingDept.getId());
        bobTicket = ticketRepository.save(bobTicket);
    }

    @Test
    @DisplayName("FR-35 multi-criteria filters narrow /api/v1/tickets accurately and /my isolates requester")
    void shouldFilterTicketsWithMultiCriteriaAndEnforceMyScoping() throws Exception {
        mockMvc.perform(get("/api/v1/tickets")
                        .header("Authorization", resolverToken)
                        .param("priority", "P1")
                        .param("departmentId", String.valueOf(sreDept.getId()))
                        .param("assigneeId", String.valueOf(resolver.getId()))
                        .param("slaState", "AT_RISK")
                        .param("keyword", "Kafka"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].ticketNumber", is("DOS-P2-1001")));

        mockMvc.perform(get("/api/v1/tickets/my")
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].ticketNumber", is("DOS-P2-1001")));

        // Requester cannot query global /api/v1/tickets search endpoint
        mockMvc.perform(get("/api/v1/tickets")
                        .header("Authorization", aliceToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("FR-36 blocks requester IDOR on tickets/comments and hides internal resolver notes")
    void shouldPreventRequesterIdorAndHideInternalNotes() throws Exception {
        // Bob cannot read Alice's ticket or comments
        mockMvc.perform(get("/api/v1/tickets/{id}", aliceTicket.getId())
                        .header("Authorization", bobToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/tickets/{id}/comments", aliceTicket.getId())
                        .header("Authorization", bobToken))
                .andExpect(status().isForbidden());

        // Alice cannot post an internal note
        mockMvc.perform(post("/api/v1/tickets/{id}/comments", aliceTicket.getId())
                        .header("Authorization", aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TicketCommentRequest("Internal spoof", true))))
                .andExpect(status().isForbidden());

        // Resolver posts one internal note and one public note
        mockMvc.perform(post("/api/v1/tickets/{id}/comments", aliceTicket.getId())
                        .header("Authorization", resolverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TicketCommentRequest("Secret internal root cause", true))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/tickets/{id}/comments", aliceTicket.getId())
                        .header("Authorization", resolverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new TicketCommentRequest("Public update for Alice", false))))
                .andExpect(status().isCreated());

        // Alice sees only public note
        mockMvc.perform(get("/api/v1/tickets/{id}/comments", aliceTicket.getId())
                        .header("Authorization", aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].commentText", is("Public update for Alice")))
                .andExpect(jsonPath("$[*].commentText", not(hasItem("Secret internal root cause"))));

        // Resolver sees both
        mockMvc.perform(get("/api/v1/tickets/{id}/comments", aliceTicket.getId())
                        .header("Authorization", resolverToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));
    }
}
