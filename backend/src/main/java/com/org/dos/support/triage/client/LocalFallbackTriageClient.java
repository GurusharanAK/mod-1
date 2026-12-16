package com.org.dos.support.triage.client;

import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Deterministic rule-based fallback classification engine.
 * Active during local development, automated integration testing, and as fallback during API outages.
 * Evaluates explicit domain keywords before length-based ambiguity checks, supports canonical department
 * codes with legacy aliases (ENG_CORE <-> PLATFORM_ENGINEERING, HR_OPS <-> HR_FACILITIES), and routes
 * unmatched/ambiguous tickets to MANUAL_TRIAGE (< 0.75 confidence).
 * Traceability: FR-05, FR-06, FR-07, FR-08, FR-29, FR-31
 */
@Component
public class LocalFallbackTriageClient implements TriageClient {

    public static final String MODEL_VERSION = "dos-fallback-rules-v1.0";

    private static final Map<String, String> CODE_ALIASES = Map.of(
            "ENG_CORE", "PLATFORM_ENGINEERING",
            "PLATFORM_ENGINEERING", "ENG_CORE",
            "HR_OPS", "HR_FACILITIES",
            "HR_FACILITIES", "HR_OPS"
    );

    private static final List<DomainRule> DOMAIN_RULES = List.of(
            new DomainRule(
                    "INFOSEC",
                    List.of("security", "infosec", "vpn", "compliance", "access control"),
                    "Network & Security",
                    "Security / Access Control",
                    new BigDecimal("0.9200"),
                    "Security-sensitive credential, VPN gateway, access control, or compliance issue detected.",
                    List.of("Security or authentication issue reported"),
                    List.of("Access or compliance review required"),
                    compileKeywords(
                            "security", "phishing", "breach", "vulnerability", "vulnerabilities",
                            "compliance", "audit", "unauthorized", "vpn", "mfa", "sso",
                            "token", "tokens", "credential", "credentials",
                            "tls", "ssl", "firewall", "certificate", "certificates"
                    )
            ),
            new DomainRule(
                    "DEVOPS_INFRA",
                    List.of("devops", "infrastructure", "cloud", "ci/cd", "kubernetes"),
                    "Cloud Infrastructure",
                    "Server & Container Infrastructure",
                    new BigDecimal("0.8900"),
                    "Infrastructure, cloud platform, database, or deployment pipeline issue identified.",
                    List.of("Infrastructure or service connectivity degradation"),
                    List.of("Core platform impacted"),
                    compileKeywords(
                            "kubernetes", "k8s", "docker", "pod", "pods", "container", "containers",
                            "aws", "azure", "gcp",
                            "ci/cd", "jenkins", "pipeline", "pipelines", "redis",
                            "database", "databases", "mysql", "server", "servers",
                            "outage", "outages", "502", "503", "timeout", "timeouts",
                            "deployment", "deployments", "deploy", "terraform", "cloud"
                    )
            ),
            new DomainRule(
                    "ENG_CORE",
                    List.of("engineering", "platform core", "applications", "microservices"),
                    "Application Defect",
                    "Web Portal / Core API",
                    new BigDecimal("0.8800"),
                    "Application, API, microservice, or client-side defect identified.",
                    List.of("Application defect or runtime error reported"),
                    List.of("User workflow interrupted"),
                    compileKeywords(
                            "api", "apis", "backend", "microservice", "microservices",
                            "bug", "bugs", "exception", "exceptions", "nullpointer", "nullpointerexception",
                            "crash", "crashes", "crashing", "memory leak", "oom", "out of memory",
                            "endpoint", "endpoints",
                            "frontend", "ui", "react", "code",
                            "button", "checkout", "overlap", "render", "rendering"
                    )
            ),
            new DomainRule(
                    "HR_OPS",
                    List.of("hr", "human resources", "facilities", "onboarding", "workplace"),
                    "HR & Workplace Operations",
                    "HR Systems & Policies",
                    new BigDecimal("0.8600"),
                    "HR operations, company policy, employee onboarding, or workplace facilities request identified.",
                    List.of("HR or policy request reported"),
                    List.of("Employee administrative support needed"),
                    compileKeywords(
                            "hr", "policy", "policies", "verification", "onboarding",
                            "leave", "payroll", "salary", "benefits", "benefit",
                            "employee", "employees", "badge", "badges", "access card",
                            "desk", "desks", "chair", "chairs", "facilities", "facility"
                    )
            ),
            new DomainRule(
                    "IT_SUPPORT",
                    List.of("it support", "workplace support", "desktop", "hardware"),
                    "Desktop & Office Software",
                    "Workstation Tools",
                    new BigDecimal("0.8400"),
                    "Workstation hardware, peripheral, or desktop office software support request identified.",
                    List.of("Workstation or office software issue reported"),
                    List.of("Employee productivity impacted"),
                    compileKeywords(
                            "laptop", "laptops", "printer", "printers", "monitor", "monitors",
                            "wifi", "wi-fi", "keyboard", "mouse", "outlook", "office",
                            "zoom", "slack", "workstation", "workstations",
                            "hardware", "software license", "software licenses"
                    )
            )
    );

    @Override
    public String getModelVersion() {
        return MODEL_VERSION;
    }

    @Override
    public TriageClassificationResult classify(Ticket ticket, List<Department> allowedDepartments) {
        String rawTitle = ticket.getTitle() != null ? ticket.getTitle() : "";
        String rawDesc = ticket.getDescription() != null ? ticket.getDescription() : "";
        String text = (rawTitle + " " + rawDesc).trim().toLowerCase(Locale.ROOT);

        // 1. Evaluate explicit domain keywords BEFORE length/ambiguity checks
        DomainMatch bestMatch = findBestDomainMatch(text);

        // 2. Ambiguity / sparse-input check (< 25 chars or generic plea)
        boolean isSparse = text.length() < 25
                || text.contains("need help")
                || (text.contains("broken") && text.length() < 35);

        if (isSparse) {
            if (bestMatch != null) {
                DomainRule rule = bestMatch.rule();
                return buildResult(
                        allowedDepartments,
                        rule.canonicalCode(),
                        rule.nameHints(),
                        rule.category(),
                        rule.affectedService(),
                        determinePriority(rule.canonicalCode(), text),
                        new BigDecimal("0.6000"),
                        "Matched domain keywords (" + String.join(", ", bestMatch.matchedKeywords())
                                + ") but description is too sparse for autonomous classification. Requires human agent review.",
                        List.of("Sparse ticket details"),
                        List.of("Requires human confirmation"),
                        bestMatch.matchedKeywords()
                );
            }

            return buildResult(
                    allowedDepartments,
                    "IT_SUPPORT",
                    List.of("it support", "desktop", "hardware"),
                    "Unclassified",
                    "Unknown",
                    TicketPriority.P3,
                    new BigDecimal("0.5500"),
                    "Description is too sparse or ambiguous for autonomous classification. Requires human agent review.",
                    List.of("Vague user report", "Insufficient technical details"),
                    List.of("Unspecified urgency"),
                    List.of("help", "issue")
            );
        }

        // 3. Explicit domain match with sufficient detail -> high confidence
        if (bestMatch != null) {
            DomainRule rule = bestMatch.rule();
            return buildResult(
                    allowedDepartments,
                    rule.canonicalCode(),
                    rule.nameHints(),
                    rule.category(),
                    rule.affectedService(),
                    determinePriority(rule.canonicalCode(), text),
                    rule.confidence(),
                    rule.rationale(),
                    rule.symptoms(),
                    rule.urgencyIndicators(),
                    bestMatch.matchedKeywords()
            );
        }

        // 4. Default catch-all when NO domain keywords matched -> low confidence (< 0.75) -> MANUAL_TRIAGE
        TicketPriority prio = text.contains("urgent") ? TicketPriority.P2 : TicketPriority.P3;
        return buildResult(
                allowedDepartments,
                "IT_SUPPORT",
                List.of("it support", "desktop", "hardware"),
                "Unclassified",
                "General Support",
                prio,
                new BigDecimal("0.5800"),
                "No explicit domain keywords matched; confidence is below threshold and ticket requires manual triage review.",
                List.of("No specific technical or operational domain keywords matched"),
                List.of("Requires manual department assignment"),
                List.of("general", "unclassified")
        );
    }

    private DomainMatch findBestDomainMatch(String text) {
        DomainRule bestRule = null;
        List<String> bestHits = List.of();

        for (DomainRule rule : DOMAIN_RULES) {
            List<String> hits = new ArrayList<>();
            for (Map.Entry<String, Pattern> entry : rule.keywordPatterns().entrySet()) {
                if (entry.getValue().matcher(text).find()) {
                    hits.add(entry.getKey());
                }
            }
            if (hits.size() > bestHits.size()) {
                bestRule = rule;
                bestHits = hits;
            }
        }
        return bestRule != null ? new DomainMatch(bestRule, bestHits) : null;
    }

    private TicketPriority determinePriority(String canonicalCode, String text) {
        return switch (canonicalCode) {
            case "INFOSEC" -> (text.contains("outage") || text.contains("all users") || text.contains("breach"))
                    ? TicketPriority.P1 : TicketPriority.P2;
            case "DEVOPS_INFRA" -> (text.contains("production") || text.contains("critical") || text.contains("outage"))
                    ? TicketPriority.P1 : TicketPriority.P2;
            case "ENG_CORE" -> (text.contains("crash") && text.contains("critical"))
                    ? TicketPriority.P1 : TicketPriority.P3;
            case "HR_OPS" -> text.contains("urgent") ? TicketPriority.P3 : TicketPriority.P4;
            default -> text.contains("urgent") ? TicketPriority.P2 : TicketPriority.P3;
        };
    }

    private TriageClassificationResult buildResult(
            List<Department> allowedDepartments,
            String canonicalCode,
            List<String> nameHints,
            String category,
            String service,
            TicketPriority priority,
            BigDecimal confidence,
            String rationale,
            List<String> symptoms,
            List<String> urgency,
            List<String> keywords) {

        String matchedCode = resolveDepartmentCode(allowedDepartments, canonicalCode, nameHints);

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

    private String resolveDepartmentCode(
            List<Department> allowedDepartments,
            String canonicalCode,
            List<String> nameHints) {
        if (allowedDepartments == null || allowedDepartments.isEmpty()) {
            return canonicalCode;
        }

        List<Department> active = allowedDepartments.stream()
                .filter(d -> d != null && d.isActive() && d.getCode() != null)
                .toList();

        // 1. Canonical code match
        Optional<String> exact = active.stream()
                .filter(d -> d.getCode().equalsIgnoreCase(canonicalCode))
                .map(Department::getCode)
                .findFirst();
        if (exact.isPresent()) {
            return exact.get();
        }

        // 2. Alias match (HR_OPS <-> HR_FACILITIES, ENG_CORE <-> PLATFORM_ENGINEERING)
        String alias = CODE_ALIASES.get(canonicalCode.toUpperCase(Locale.ROOT));
        if (alias != null) {
            Optional<String> aliasMatch = active.stream()
                    .filter(d -> d.getCode().equalsIgnoreCase(alias))
                    .map(Department::getCode)
                    .findFirst();
            if (aliasMatch.isPresent()) {
                return aliasMatch.get();
            }
        }

        // 3. Name / description match
        if (nameHints != null && !nameHints.isEmpty()) {
            Optional<String> hintMatch = active.stream()
                    .filter(d -> {
                        String haystack = ((d.getName() != null ? d.getName() : "") + " "
                                + (d.getDescription() != null ? d.getDescription() : "")).toLowerCase(Locale.ROOT);
                        return nameHints.stream().anyMatch(haystack::contains);
                    })
                    .map(Department::getCode)
                    .findFirst();
            if (hintMatch.isPresent()) {
                return hintMatch.get();
            }
        }

        // Do not blindly fall back to allowedDepartments.get(0); let TriageService route unmatched codes to MANUAL_TRIAGE
        return canonicalCode;
    }

    private static Map<String, Pattern> compileKeywords(String... keywords) {
        Map<String, Pattern> compiled = new LinkedHashMap<>();
        for (String kw : keywords) {
            String regex = "(?<![a-z0-9])" + Pattern.quote(kw.toLowerCase(Locale.ROOT)) + "(?![a-z0-9])";
            compiled.put(kw, Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
        }
        return compiled;
    }

    private record DomainRule(
            String canonicalCode,
            List<String> nameHints,
            String category,
            String affectedService,
            BigDecimal confidence,
            String rationale,
            List<String> symptoms,
            List<String> urgencyIndicators,
            Map<String, Pattern> keywordPatterns
    ) {}

    private record DomainMatch(DomainRule rule, List<String> matchedKeywords) {}
}
