package com.org.dos.support.integration.git.client;

import com.org.dos.support.integration.git.dto.GitCommitDto;
import com.org.dos.support.integration.git.dto.GitPullRequestDto;

import java.util.List;

/**
 * Phase 2 interface for associating commits and PRs with tickets.
 * Traceability: FR-24, §8
 */
public interface GitIntegrationClient {
    List<GitCommitDto> getAssociatedCommits(String ticketNumber);
    List<GitPullRequestDto> getAssociatedPullRequests(String ticketNumber);
}
