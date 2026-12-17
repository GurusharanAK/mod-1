package com.org.dos.support.integration.jira.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record ConnectJiraAccountRequest(
        String jiraSiteUrl,
        @NotBlank(message = "Jira email is required")
        @Email(message = "Jira email must be a valid email address")
        String jiraEmail,
        @NotBlank(message = "Jira API token is required")
        String apiToken
) {}
