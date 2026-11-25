package com.org.dos.support.ticket.api;

import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.dto.TicketSubmitRequest;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.repository.TicketSpecifications;
import com.org.dos.support.ticket.service.TicketService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.List;

/**
 * REST controller for ticket submission and multi-criteria search/querying (FR-01..04, FR-35, FR-36).
 */
@RestController
@RequestMapping("/api/v1/tickets")
@Tag(name = "Tickets", description = "Endpoints for submitting and querying support tickets and bug defects")
@SecurityRequirement(name = "bearerAuth")
public class TicketController {

    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(
            summary = "Submit a new ticket with optional visual attachments (FR-01, FR-02)",
            description = "Creates a ticket, associates immutable requester metadata (FR-03), inspects attachments with magic bytes (FR-27), and queues AI triage asynchronously (NFR-04, NFR-16)."
    )
    @ApiResponse(responseCode = "201", description = "Ticket submitted successfully with immediate acknowledgement")
    public ResponseEntity<TicketResponse> submitTicketWithAttachments(
            @Valid @RequestPart("ticket") TicketSubmitRequest request,
            @RequestPart(value = "files", required = false) MultipartFile[] files) {
        TicketResponse response = ticketService.submitTicket(request, files);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(
            summary = "Submit a new ticket without attachments (FR-01)",
            description = "Convenience endpoint for submitting text-only tickets via JSON payload."
    )
    @ApiResponse(responseCode = "201", description = "Ticket submitted successfully with immediate acknowledgement")
    public ResponseEntity<TicketResponse> submitTicketJson(
            @Valid @RequestBody TicketSubmitRequest request) {
        TicketResponse response = ticketService.submitTicket(request, null);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Get ticket details by database ID", description = "Returns full ticket details including attachments, comments, and integration links")
    public ResponseEntity<TicketResponse> getTicketById(@PathVariable Long id) {
        TicketResponse response = ticketService.getTicketById(id);
        return ResponseEntity.ok()
                .eTag("\"" + response.version() + "\"")
                .body(response);
    }

    @GetMapping("/number/{ticketNumber}")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Get ticket details by business identifier (FR-04)", description = "Format: DOS-YYYYMMDD-XXXX")
    public ResponseEntity<TicketResponse> getTicketByNumber(@PathVariable String ticketNumber) {
        TicketResponse response = ticketService.getTicketByNumber(ticketNumber);
        return ResponseEntity.ok()
                .eTag("\"" + response.version() + "\"")
                .body(response);
    }

    @GetMapping("/my")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Search and list tickets submitted by current authenticated user (FR-35, FR-36)")
    public ResponseEntity<Page<TicketResponse>> getMyTickets(
            @RequestParam(required = false) String ticketNumber,
            @RequestParam(required = false) List<TicketStatus> status,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) TicketPriority priority,
            @RequestParam(required = false) String slaState,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdTo,
            @RequestParam(required = false) String keyword,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        TicketSpecifications.SearchCriteria criteria = new TicketSpecifications.SearchCriteria(
                ticketNumber, null, status, departmentId, priority, null, slaState, createdFrom, createdTo, keyword);
        return ResponseEntity.ok(ticketService.searchMyTickets(criteria, pageable));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Multi-criteria search across tickets (FR-35, FR-41)")
    public ResponseEntity<Page<TicketResponse>> getAllTickets(
            @RequestParam(required = false) String ticketNumber,
            @RequestParam(required = false) Long requesterId,
            @RequestParam(required = false) List<TicketStatus> status,
            @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) TicketPriority priority,
            @RequestParam(required = false) Long assigneeId,
            @RequestParam(required = false) String slaState,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant createdTo,
            @RequestParam(required = false) String keyword,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        TicketSpecifications.SearchCriteria criteria = new TicketSpecifications.SearchCriteria(
                ticketNumber, requesterId, status, departmentId, priority, assigneeId,
                slaState, createdFrom, createdTo, keyword);
        return ResponseEntity.ok(ticketService.searchTickets(criteria, pageable));
    }
}
