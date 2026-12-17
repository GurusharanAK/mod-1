package com.org.dos.support.controller.integration;

import com.org.dos.support.entity.User;
import com.org.dos.support.repository.UserRepository;
import com.org.dos.support.security.UserContext;
import com.org.dos.support.security.UserPrincipal;
import com.org.dos.support.exception.BusinessException;
import com.org.dos.support.enums.ErrorCode;
import com.org.dos.support.request.CreateJiraIssueRequest;
import com.org.dos.support.response.JiraIssueResponse;
import com.org.dos.support.service.integration.JiraService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Controller for Jira engineering tool integration (create, link existing, outbound sync).
 * Traceability: FR-22, §8, P1 §3.4
 */
@RestController
@RequestMapping("/api/v1/integrations/jira")
@Tag(name = "Jira Integrations", description = "Create, link, and synchronize engineering issues in Jira")
public class JiraIntegrationController {

    private final JiraService jiraService;
    private final UserRepository userRepository;
    private final UserContext userContext;

    public JiraIntegrationController(
            JiraService jiraService,
            UserRepository userRepository,
            UserContext userContext) {
        this.jiraService = jiraService;
        this.userRepository = userRepository;
        this.userContext = userContext;
    }

    @PostMapping("/{ticketId}/create")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Create linked Jira issue", description = "Creates a linked Jira bug/issue and stores external reference")
    public ResponseEntity<JiraIssueResponse> createJiraIssue(
            @PathVariable Long ticketId,
            @Valid @RequestBody CreateJiraIssueRequest request) {
        return ResponseEntity.ok(jiraService.createOrLinkIssue(ticketId, request, getCurrentUser()));
    }

    @PostMapping("/{ticketId}/link")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Link an existing Jira issue to a ticket")
    public ResponseEntity<JiraIssueResponse> linkExistingJiraIssue(
            @PathVariable Long ticketId,
            @Valid @RequestBody LinkJiraIssueRequest request) {
        return ResponseEntity.ok(jiraService.linkExistingIssue(
                ticketId, request.externalKey(), request.externalUrl(), getCurrentUser()));
    }

    @PostMapping("/{ticketId}/sync")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Synchronize ticket status to linked Jira issue")
    public ResponseEntity<Void> syncJiraStatus(@PathVariable Long ticketId) {
        jiraService.syncStatusToExternal(ticketId, getCurrentUser());
        return ResponseEntity.noContent().build();
    }

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found"));
    }

    public record LinkJiraIssueRequest(
            @NotBlank(message = "External Jira key is required") String externalKey,
            String externalUrl
    ) {}
}
