package com.org.dos.support.controller.integration;

import com.org.dos.support.entity.User;
import com.org.dos.support.repository.UserRepository;
import com.org.dos.support.security.UserContext;
import com.org.dos.support.security.UserPrincipal;
import com.org.dos.support.exception.BusinessException;
import com.org.dos.support.enums.ErrorCode;
import com.org.dos.support.response.FailedIntegrationResponse;
import com.org.dos.support.service.integration.IntegrationRetryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Controller for managing the dead-letter integration failure queue and manual retries.
 * Traceability: FR-22, FR-23, NFR-07, §8.1
 */
@RestController
@RequestMapping("/api/v1/integrations/failed")
@Tag(name = "Failed Integrations", description = "Dead-letter queue inspection and manual retry execution")
public class FailedIntegrationController {

    private final IntegrationRetryService retryService;
    private final UserRepository userRepository;
    private final UserContext userContext;

    public FailedIntegrationController(
            IntegrationRetryService retryService,
            UserRepository userRepository,
            UserContext userContext) {
        this.retryService = retryService;
        this.userRepository = userRepository;
        this.userContext = userContext;
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "List failed integrations", description = "Query dead-letter integration failures with pagination and system filter")
    public ResponseEntity<Page<FailedIntegrationResponse>> getFailedIntegrations(
            @RequestParam(required = false) String systemType,
            @PageableDefault(size = 20) Pageable pageable) {

        return ResponseEntity.ok(retryService.getFailedIntegrations(systemType, pageable));
    }

    @PostMapping("/{id}/retry")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Manually retry failed integration", description = "Forces immediate retry of a dead-letter integration item")
    public ResponseEntity<FailedIntegrationResponse> retryFailedIntegration(@PathVariable Long id) {
        User actor = getCurrentUser();
        return ResponseEntity.ok(retryService.manualRetry(id, actor));
    }

    private User getCurrentUser() {
        UserPrincipal principal = userContext.getCurrentUser()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required"));
        return userRepository.findById(principal.getId())
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND, "User not found"));
    }
}
