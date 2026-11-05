package com.org.dos.support.triage.client;

import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic rule-based fallback classification engine.
 * Active during local development, automated integration testing, and as fallback during API outages.
 * Demonstrates high-confidence classification (> 0.75) for explicit tickets,
 * and low-confidence classification (< 0.75) for ambiguous/sparse tickets to trigger the manual triage review queue.
 * Traceability: FR-05, FR-06, FR-07, FR-08, FR-29, FR-31
 */
@Component
public class LocalFallbackTriageClient implements TriageClient {

    private static final String MODEL_VERSION = "dos-fallback-rules-v1.0";

    @Override
    public String getModelVersion() {
        return MODEL_VERSION;
    }

    @Override
    public TriageClassificationResult classify(Ticket ticket, List<Department> allowedDepartments) {
        String text = ((ticket.getTitle() != null ? ticket.getTitle() : "") + " " +
                (ticket.getDescription() != null ? ticket.getDescription() : "")).toLowerCase(Locale.ROOT);

        // Ambiguity check: sparse or generic inputs yield low confidence (< 0.75) to exercise MANUAL_TRIAGE (FR-31)
        if (text.trim().length() < 25 || text.contains("need help") || text.contains("broken") && text.length() < 35) {
            Department fallbackDept = allowedDepartments.stream()
                    .filter(d -> d.getCode().equalsIgnoreCase("IT_SUPPORT"))
                    .findFirst()
                    .orElse(allowedDepartments.isEmpty() ? null : allowedDepartments.get(0));

            return new TriageClassificationResult(
                    TicketType.BUG,
                    "Unclassified",
                    "Unknown",
                    fallbackDept != null ? fallbackDept.getCode() : "IT_SUPPORT",
                    TicketPriority.P3,
                    new BigDecimal("0.5500"), // Below 0.75 threshold -> routes to MANUAL_TRIAGE
                    "Description is too sparse or ambiguous for autonomous classification. Requires human agent review.",
                    List.of("Vague user report", "Insufficient technical details"),
                    List.of("Unspecified urgency"),
                    List.of("help", "issue"),
                    "{\"confidence\": 0.55, \"route\": \"MANUAL_TRIAGE\"}"
            );
        }

        // Rule: Security / VPN / Auth / Certificate
        if (text.contains("vpn") || text.contains("tls") || text.contains("ssl") || text.contains("firewall")
                || text.contains("security") || text.contains("certificate") || text.contains("token") || text.contains("unauthorized")) {
            return buildResult(
                    allowedDepartments,
                    "INFOSEC",
                    "Network & Security",
                    "GlobalProtect VPN / Auth",
                    text.contains("outage") || text.contains("all users") ? TicketPriority.P1 : TicketPriority.P2,
                    new BigDecimal("0.9200"),
                    "Security-sensitive credential, VPN gateway, or certificate error detected.",
                    List.of("Handshake failure", "TLS alert"),
                    List.of("Access blocked"),
                    List.of("vpn", "tls", "security")
            );
        }

        // Rule: Cloud Infra / DevOps / Servers / Pipelines
        if (text.contains("server") || text.contains("cloud") || text.contains("k8s") || text.contains("kubernetes")
                || text.contains("pipeline") || text.contains("deploy") || text.contains("database") || text.contains("mysql") || text.contains("redis")) {
            return buildResult(
                    allowedDepartments,
                    "DEVOPS_INFRA",
                    "Cloud Infrastructure",
                    "Server & Container Infrastructure",
                    text.contains("production") || text.contains("critical") ? TicketPriority.P1 : TicketPriority.P2,
                    new BigDecimal("0.8900"),
                    "Infrastructure or server pipeline error identified.",
                    List.of("Service connectivity degradation"),
                    List.of("Core platform impacted"),
                    List.of("cloud", "server", "pipeline")
            );
        }

        // Rule: Platform / Software / Application Defect
        if (text.contains("bug") || text.contains("crash") || text.contains("exception") || text.contains("nullpointer")
                || text.contains("ui") || text.contains("button") || text.contains("checkout") || text.contains("overlap") || text.contains("render")) {
            return buildResult(
                    allowedDepartments,
                    "PLATFORM_ENGINEERING",
                    "Application Defect",
                    "Web Portal / UI",
                    text.contains("crash") && text.contains("critical") ? TicketPriority.P1 : TicketPriority.P3,
                    new BigDecimal("0.8800"),
                    "Application rendering or client-side runtime exception.",
                    List.of("UI element overlap", "Client crash"),
                    List.of("User workflow interrupted"),
                    List.of("bug", "ui", "crash")
            );
        }

        // Rule: HR / Facilities / Office
        if (text.contains("hr") || text.contains("leave") || text.contains("payroll") || text.contains("salary")
                || text.contains("badge") || text.contains("access card") || text.contains("desk") || text.contains("chair")) {
            return buildResult(
                    allowedDepartments,
                    "HR_FACILITIES",
                    "Workplace Services",
                    "Badge / Office Facilities",
                    TicketPriority.P4,
                    new BigDecimal("0.8600"),
                    "Physical workplace or employee administrative request.",
                    List.of("Access card request"),
                    List.of("Standard priority"),
                    List.of("badge", "office")
            );
        }

        // Default: IT Support
        TicketPriority prio = text.contains("urgent") ? TicketPriority.P2 : TicketPriority.P3;
        return buildResult(
                allowedDepartments,
                "IT_SUPPORT",
                "Desktop & Office Software",
                "Workstation Tools",
                prio,
                new BigDecimal("0.8200"),
                "Standard office tool or hardware assistance request.",
                List.of("Application crash upon search"),
                List.of("Employee productivity impacted"),
                List.of("desktop", "software")
        );
    }

    private TriageClassificationResult buildResult(
            List<Department> allowedDepartments,
            String deptCode,
            String category,
            String service,
            TicketPriority priority,
            BigDecimal confidence,
            String rationale,
            List<String> symptoms,
            List<String> urgency,
            List<String> keywords) {

        String matchedCode = allowedDepartments.stream()
                .filter(d -> d.getCode().equalsIgnoreCase(deptCode))
                .map(Department::getCode)
                .findFirst()
                .orElse(allowedDepartments.isEmpty() ? deptCode : allowedDepartments.get(0).getCode());

        String rawJson = String.format(
                "{\"recommended_department\":\"%s\",\"recommended_priority\":\"%s\",\"confidence_score\":%s}",
                matchedCode, priority.name(), confidence
        );

        return new TriageClassificationResult(
                TicketType.BUG,
                category,
                service,
                matchedCode,
                priority,
                confidence,
                rationale,
                symptoms,
                urgency,
                keywords,
                rawJson
        );
    }
}
