package com.org.dos.support.triage.client;

import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;

import java.util.List;

/**
 * Replaceable interface for AI Triage classification providers.
 * Supports Anthropic Claude, corporate LLMs, and local deterministic fallbacks.
 * Traceability: FR-05, FR-06, OQ-10, OQ-11
 */
public interface TriageClient {

    /**
     * Analyzes ticket facts and metadata, returning validated structured classification.
     */
    TriageClassificationResult classify(Ticket ticket, List<Department> allowedDepartments);

    /**
     * Returns the name/version of the classification model in use.
     */
    String getModelVersion();
}
