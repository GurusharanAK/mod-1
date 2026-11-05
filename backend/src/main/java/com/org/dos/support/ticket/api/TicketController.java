package com.org.dos.support.ticket.api;

import com.org.dos.support.ticket.dto.TicketResponse;
import com.org.dos.support.ticket.dto.TicketSubmitRequest;
import com.org.dos.support.ticket.model.TicketStatus;
import com.org.dos.support.ticket.service.TicketService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * REST controller for ticket submission and querying.
 * Traceability: FR-01, FR-02, FR-03, FR-04, FR-28, FR-35, FR-36, FR-41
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
    @Operation(summary = "Get ticket details by database ID", description = "Returns full ticket details including attachments and immutable requester info")
    public ResponseEntity<TicketResponse> getTicketById(@PathVariable Long id) {
        return ResponseEntity.ok(ticketService.getTicketById(id));
    }

    @GetMapping("/number/{ticketNumber}")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Get ticket details by business identifier (FR-04)", description = "Format: DOS-YYYYMMDD-XXXX")
    public ResponseEntity<TicketResponse> getTicketByNumber(@PathVariable String ticketNumber) {
        return ResponseEntity.ok(ticketService.getTicketByNumber(ticketNumber));
    }

    @GetMapping("/my")
    @PreAuthorize("hasAnyRole('REQUESTER', 'SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "List tickets submitted by current authenticated user (FR-36)", description = "Paginated list of tickets raised by the current user")
    public ResponseEntity<Page<TicketResponse>> getMyTickets(
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ticketService.getMyTickets(pageable));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('SUPPORT_AGENT', 'RESOLVER', 'ADMINISTRATOR')")
    @Operation(summary = "Search and list all tickets (FR-35, FR-41)", description = "Allows support agents, resolvers, and administrators to browse tickets with optional status filtering")
    public ResponseEntity<Page<TicketResponse>> getAllTickets(
            @RequestParam(required = false) TicketStatus status,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(ticketService.getTickets(status, pageable));
    }
}
