package com.org.dos.support.integration.jira.model;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Per-user encrypted Jira Cloud credentials and verified accountId.
 */
@Entity
@Table(name = "user_jira_connections")
public class UserJiraConnection {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, unique = true)
    private Long userId;

    @Column(name = "jira_site_url", nullable = false, length = 255)
    private String jiraSiteUrl;

    @Column(name = "jira_email", nullable = false, length = 255)
    private String jiraEmail;

    @Column(name = "jira_account_id", nullable = false, length = 128)
    private String jiraAccountId;

    @Column(name = "api_token_enc", nullable = false, columnDefinition = "TEXT")
    private String apiTokenEnc;

    @Column(name = "connected_at", nullable = false, updatable = false)
    private Instant connectedAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public UserJiraConnection() {
    }

    public UserJiraConnection(Long userId, String jiraSiteUrl, String jiraEmail, String jiraAccountId, String apiTokenEnc) {
        this.userId = userId;
        this.jiraSiteUrl = jiraSiteUrl;
        this.jiraEmail = jiraEmail;
        this.jiraAccountId = jiraAccountId;
        this.apiTokenEnc = apiTokenEnc;
        this.connectedAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getJiraSiteUrl() {
        return jiraSiteUrl;
    }

    public void setJiraSiteUrl(String jiraSiteUrl) {
        this.jiraSiteUrl = jiraSiteUrl;
    }

    public String getJiraEmail() {
        return jiraEmail;
    }

    public void setJiraEmail(String jiraEmail) {
        this.jiraEmail = jiraEmail;
    }

    public String getJiraAccountId() {
        return jiraAccountId;
    }

    public void setJiraAccountId(String jiraAccountId) {
        this.jiraAccountId = jiraAccountId;
    }

    public String getApiTokenEnc() {
        return apiTokenEnc;
    }

    public void setApiTokenEnc(String apiTokenEnc) {
        this.apiTokenEnc = apiTokenEnc;
    }

    public Instant getConnectedAt() {
        return connectedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
