package com.org.dos.support.integration.jira.service;

import com.org.dos.support.audit.service.AuditService;
import com.org.dos.support.auth.security.UserPrincipal;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.integration.jira.client.JiraClient;
import com.org.dos.support.integration.jira.dto.ConnectJiraAccountRequest;
import com.org.dos.support.integration.jira.dto.JiraConnectionStatusResponse;
import com.org.dos.support.integration.jira.dto.ResolvedJiraCredentials;
import com.org.dos.support.integration.jira.model.UserJiraConnection;
import com.org.dos.support.integration.jira.repository.UserJiraConnectionRepository;
import com.org.dos.support.integration.jira.security.JiraTokenEncryptionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetAddress;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Manages per-user encrypted Jira Cloud credentials with live /myself verification
 * outside database transactions.
 */
@Service
public class UserJiraConnectionService {

    private static final Logger log = LoggerFactory.getLogger(UserJiraConnectionService.class);

    private final UserJiraConnectionRepository connectionRepository;
    private final JiraTokenEncryptionService encryptionService;
    private final JiraClient jiraClient;
    private final AuditService auditService;
    private final PlatformTransactionManager transactionManager;
    private final Environment environment;
    private final String defaultJiraBaseUrl;

    @Autowired
    public UserJiraConnectionService(
            UserJiraConnectionRepository connectionRepository,
            JiraTokenEncryptionService encryptionService,
            JiraClient jiraClient,
            @Autowired(required = false) AuditService auditService,
            @Autowired(required = false) PlatformTransactionManager transactionManager,
            @Autowired(required = false) Environment environment,
            @Value("${dos.integrations.jira.base-url:http://localhost:8088/jira}") String defaultJiraBaseUrl) {
        this.connectionRepository = connectionRepository;
        this.encryptionService = encryptionService;
        this.jiraClient = jiraClient;
        this.auditService = auditService;
        this.transactionManager = transactionManager;
        this.environment = environment;
        this.defaultJiraBaseUrl = defaultJiraBaseUrl != null ? defaultJiraBaseUrl.trim() : "http://localhost:8088/jira";
    }

    public JiraConnectionStatusResponse connectMyJiraAccount(UserPrincipal actor, ConnectJiraAccountRequest request) {
        if (actor == null) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required");
        }
        String normalizedSiteUrl = normalizeAndValidateSiteUrl(request.jiraSiteUrl());
        String trimmedEmail = request.jiraEmail().trim();
        String rawToken = request.apiToken().trim();

        // External HTTP verification strictly outside DB transaction
        String verifiedAccountId = jiraClient.verifyUserCredentials(normalizedSiteUrl, trimmedEmail, rawToken);
        String encryptedToken = encryptionService.encrypt(rawToken);

        UserJiraConnection saved = runInRequiredTx(() -> {
            UserJiraConnection conn = connectionRepository.findByUserId(actor.getId())
                    .orElseGet(() -> new UserJiraConnection(
                            actor.getId(), normalizedSiteUrl, trimmedEmail, verifiedAccountId, encryptedToken));
            conn.setJiraSiteUrl(normalizedSiteUrl);
            conn.setJiraEmail(trimmedEmail);
            conn.setJiraAccountId(verifiedAccountId);
            conn.setApiTokenEnc(encryptedToken);
            UserJiraConnection persisted = connectionRepository.saveAndFlush(conn);

            if (auditService != null) {
                auditService.logEvent(
                        "USER_JIRA_CONNECTION",
                        String.valueOf(actor.getId()),
                        "JIRA_ACCOUNT_CONNECTED",
                        actor.getUsername(),
                        "USER",
                        null,
                        Map.of(
                                "jiraEmail", trimmedEmail,
                                "jiraAccountId", verifiedAccountId,
                                "jiraSiteUrl", normalizedSiteUrl
                        )
                );
            }
            return persisted;
        });

        log.info("User [{}] connected Jira account [{}]", actor.getUsername(), verifiedAccountId);
        return toStatusResponse(saved);
    }

    public JiraConnectionStatusResponse getMyConnectionStatus(UserPrincipal actor) {
        if (actor == null) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required");
        }
        return runInRequiredTx(() -> connectionRepository.findByUserId(actor.getId())
                .map(this::toStatusResponse)
                .orElseGet(JiraConnectionStatusResponse::disconnected));
    }

    public void disconnectMyJiraAccount(UserPrincipal actor) {
        if (actor == null) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "Authentication required");
        }
        runInRequiredTx(() -> {
            connectionRepository.findByUserId(actor.getId()).ifPresent(existing -> {
                connectionRepository.delete(existing);
                if (auditService != null) {
                    auditService.logEvent(
                            "USER_JIRA_CONNECTION",
                            String.valueOf(actor.getId()),
                            "JIRA_ACCOUNT_DISCONNECTED",
                            actor.getUsername(),
                            "USER",
                            null,
                            Map.of("jiraEmail", existing.getJiraEmail())
                    );
                }
            });
            return null;
        });
        log.info("User [{}] disconnected Jira account", actor.getUsername());
    }

    public Optional<ResolvedJiraCredentials> getDecryptedCredentials(Long userId) {
        if (userId == null) {
            return Optional.empty();
        }
        return connectionRepository.findByUserId(userId)
                .map(conn -> new ResolvedJiraCredentials(
                        conn.getJiraSiteUrl(),
                        conn.getJiraEmail(),
                        encryptionService.decrypt(conn.getApiTokenEnc()),
                        conn.getJiraAccountId()
                ));
    }

    public Optional<String> getJiraAccountId(Long userId) {
        if (userId == null) {
            return Optional.empty();
        }
        return connectionRepository.findByUserId(userId)
                .map(UserJiraConnection::getJiraAccountId);
    }

    private String normalizeAndValidateSiteUrl(String rawSiteUrl) {
        String candidate = (rawSiteUrl != null && !rawSiteUrl.isBlank())
                ? rawSiteUrl.trim()
                : defaultJiraBaseUrl;
        while (candidate.endsWith("/")) {
            candidate = candidate.substring(0, candidate.length() - 1);
        }

        URI uri;
        try {
            uri = URI.create(candidate);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Invalid Jira site URL");
        }

        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        String host = uri.getHost();
        if (host == null || host.isBlank() || (!"https".equals(scheme) && !"http".equals(scheme))) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Jira site URL must be a valid HTTP/HTTPS URL");
        }

        boolean isProd = environment != null && Arrays.asList(environment.getActiveProfiles()).contains("prod");
        if (isProd) {
            if (!"https".equals(scheme)) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Jira site URL must use HTTPS in production");
            }
            try {
                InetAddress[] addresses = InetAddress.getAllByName(host);
                for (InetAddress addr : addresses) {
                    if (addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                            || addr.isSiteLocalAddress() || addr.isAnyLocalAddress()
                            || addr.isMulticastAddress()) {
                        throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                                "Jira site URL resolves to a restricted internal network address");
                    }
                }
            } catch (BusinessException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Unable to resolve Jira site host");
            }
        }
        return candidate;
    }

    private JiraConnectionStatusResponse toStatusResponse(UserJiraConnection conn) {
        return new JiraConnectionStatusResponse(
                true,
                conn.getJiraSiteUrl(),
                conn.getJiraEmail(),
                conn.getJiraAccountId(),
                conn.getConnectedAt()
        );
    }

    private <T> T runInRequiredTx(Supplier<T> action) {
        if (transactionManager == null) {
            return action.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        return template.execute(status -> action.get());
    }
}
