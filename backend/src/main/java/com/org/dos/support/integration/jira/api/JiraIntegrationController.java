package com.org.dos.support.integration.jira.api;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.jira.dto.CreateJiraIssueRequest;
import com.org.dos.support.integration.jira.dto.JiraIssueResponse;
import com.org.dos.support.integration.jira.service.JiraService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Controller for Jira engineering tool integration.
 * Traceability: FR-22, §8
 */
@RestController
@RequestMapping("/api/v1/integrations/jira")
@Tag(name = "Jira Integrations", description = "Create and link engineering issues in Jira")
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

        User actor = getCurrentUser();
        JiraIssueResponse response = jiraService.createOrLinkIssue(ticketId, request, actor);
        return ResponseEntity.ok(response);
    }

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found"));
    }
}
