package com.org.dos.support.integration.ado.api;

import com.org.dos.support.auth.model.User;
import com.org.dos.support.auth.repository.UserRepository;
import com.org.dos.support.auth.security.UserContext;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.ado.dto.AdoWorkItemResponse;
import com.org.dos.support.integration.ado.dto.CreateAdoWorkItemRequest;
import com.org.dos.support.integration.ado.service.AdoService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Controller for Azure DevOps engineering work item integration (create, link existing, outbound sync).
 * Traceability: FR-23, §8, P1 §3.4
 */
@RestController
@RequestMapping("/api/v1/integrations/ado")
@Tag(name = "Azure DevOps Integrations", description = "Create, link, and synchronize work items in Azure DevOps")
public class AdoIntegrationController {

    private final AdoService adoService;
    private final UserRepository userRepository;
    private final UserContext userContext;

    public AdoIntegrationController(
            AdoService adoService,
            UserRepository userRepository,
            UserContext userContext) {
        this.adoService = adoService;
        this.userRepository = userRepository;
        this.userContext = userContext;
    }

    @PostMapping("/{ticketId}/create")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Create linked Azure DevOps work item", description = "Creates a linked Azure DevOps bug/work-item")
    public ResponseEntity<AdoWorkItemResponse> createAdoWorkItem(
            @PathVariable Long ticketId,
            @Valid @RequestBody CreateAdoWorkItemRequest request) {
        return ResponseEntity.ok(adoService.createOrLinkWorkItem(ticketId, request, getCurrentUser()));
    }

    @PostMapping("/{ticketId}/link")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Link an existing Azure DevOps work item to a ticket")
    public ResponseEntity<AdoWorkItemResponse> linkExistingWorkItem(
            @PathVariable Long ticketId,
            @Valid @RequestBody LinkAdoWorkItemRequest request) {
        return ResponseEntity.ok(adoService.linkExistingWorkItem(
                ticketId, request.externalKey(), request.externalUrl(), getCurrentUser()));
    }

    @PostMapping("/{ticketId}/sync")
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Synchronize ticket status to linked Azure DevOps work item")
    public ResponseEntity<Void> syncAdoStatus(@PathVariable Long ticketId) {
        adoService.syncStatusToExternal(ticketId, getCurrentUser());
        return ResponseEntity.noContent().build();
    }

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found"));
    }

    public record LinkAdoWorkItemRequest(
            @NotBlank(message = "External work item key is required") String externalKey,
            String externalUrl
    ) {}
}
