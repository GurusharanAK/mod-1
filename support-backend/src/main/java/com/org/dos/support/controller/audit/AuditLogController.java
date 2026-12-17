package com.org.dos.support.controller.audit;

import com.org.dos.support.response.AuditLogResponse;
import com.org.dos.support.response.AuditVerificationResponse;
import com.org.dos.support.service.audit.AuditService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * Administrator endpoints for inspecting the append-only audit trail and verifying
 * SHA-256 hash chain cryptographic integrity.
 * Traceability: FR-26, NFR-06, §7
 */
@RestController
@RequestMapping("/api/v1/admin/audit-logs")
@Tag(name = "Audit & Compliance", description = "Cryptographic audit trail inspection and chain integrity verification")
public class AuditLogController {

    private final AuditService auditService;

    public AuditLogController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Query audit logs", description = "Returns paginated audit trail entries with optional entity filtering")
    public ResponseEntity<Page<AuditLogResponse>> getAuditLogs(
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) String entityId,
            @PageableDefault(size = 50) Pageable pageable) {

        return ResponseEntity.ok(auditService.getAuditLogs(entityType, entityId, pageable));
    }

    @PostMapping("/verify")
    @PreAuthorize("hasRole('ADMINISTRATOR')")
    @Operation(summary = "Verify cryptographic hash chain integrity (NFR-06)", description = "Iterates across all audit entries from genesis to verify SHA-256 cryptographic chain integrity and detect tampering")
    public ResponseEntity<AuditVerificationResponse> verifyChainIntegrity() {
        return ResponseEntity.ok(auditService.verifyChainIntegrity());
    }
}
