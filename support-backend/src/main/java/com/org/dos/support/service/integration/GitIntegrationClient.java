package com.org.dos.support.service.integration;

import com.org.dos.support.dto.GitCommitDto;
import com.org.dos.support.dto.GitPullRequestDto;

import java.util.List;

/**
 * Phase 2 interface for associating commits and PRs with tickets.
 * Traceability: FR-24, §8
 */
public interface GitIntegrationClient {
    List<GitCommitDto> getAssociatedCommits(String ticketNumber);
    List<GitPullRequestDto> getAssociatedPullRequests(String ticketNumber);
}
