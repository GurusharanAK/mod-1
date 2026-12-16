package com.org.dos.support.triage.client;

import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Primary dynamic AI provider router delegating between {@link ClaudeTriageClient} and
 * {@link GeminiTriageClient} based on runtime configuration {@code ai.triage.provider}.
 */
@Component
@Primary
public class RoutingTriageClient implements TriageClient {

    private static final Logger log = LoggerFactory.getLogger(RoutingTriageClient.class);

    private final ClaudeTriageClient claudeClient;
    private final GeminiTriageClient geminiClient;
    private final DynamicConfigService dynamicConfigService;
    private final String defaultProvider;

    @Autowired
    public RoutingTriageClient(
            ClaudeTriageClient claudeClient,
            GeminiTriageClient geminiClient,
            @Autowired(required = false) DynamicConfigService dynamicConfigService,
            @Value("${dos.ai.provider:CLAUDE}") String defaultProvider) {
        this.claudeClient = claudeClient;
        this.geminiClient = geminiClient;
        this.dynamicConfigService = dynamicConfigService;
        this.defaultProvider = normalizeProvider(defaultProvider, "CLAUDE");
    }

    @Override
    public TriageClassificationResult classify(Ticket ticket, List<Department> allowedDepartments) {
        TriageClient delegate = resolveAndLogDelegate(ticket);
        return delegate.classify(ticket, allowedDepartments);
    }

    @Override
    public TriageClassificationResult classify(Ticket ticket, List<Department> allowedDepartments, String systemPrompt) {
        TriageClient delegate = resolveAndLogDelegate(ticket);
        return delegate.classify(ticket, allowedDepartments, systemPrompt);
    }

    @Override
    public String getModelVersion() {
        return resolveDelegate().getModelVersion();
    }

    public String getActiveProviderName() {
        String configured = dynamicConfigService != null
                ? dynamicConfigService.getString("ai.triage.provider", defaultProvider)
                : defaultProvider;
        String normalized = configured != null ? configured.trim().toUpperCase(Locale.ROOT) : defaultProvider;
        if ("GEMINI".equals(normalized) || "CLAUDE".equals(normalized)) {
            return normalized;
        }
        log.warn("Unsupported ai.triage.provider value '{}'; falling back to default '{}'", configured, defaultProvider);
        return defaultProvider;
    }

    private TriageClient resolveAndLogDelegate(Ticket ticket) {
        String provider = getActiveProviderName();
        TriageClient delegate = "GEMINI".equals(provider) ? geminiClient : claudeClient;
        String modelVersion = delegate.getModelVersion();
        String ticketRef = ticket != null && ticket.getTicketNumber() != null ? ticket.getTicketNumber() : "unknown";
        log.info("Routing AI triage for ticket [{}] using active provider [{}] (model={})",
                ticketRef, provider, modelVersion);
        if (modelVersion != null && modelVersion.startsWith("dos-fallback-")) {
            log.warn("Active AI triage provider [{}] has no API key configured; falling back to local rule-based classifier [{}] for ticket [{}]",
                    provider, modelVersion, ticketRef);
        }
        return delegate;
    }

    private TriageClient resolveDelegate() {
        return "GEMINI".equals(getActiveProviderName()) ? geminiClient : claudeClient;
    }

    private String normalizeProvider(String candidate, String fallback) {
        if (candidate == null || candidate.isBlank()) {
            return fallback;
        }
        String upper = candidate.trim().toUpperCase(Locale.ROOT);
        return ("GEMINI".equals(upper) || "CLAUDE".equals(upper)) ? upper : fallback;
    }
}
