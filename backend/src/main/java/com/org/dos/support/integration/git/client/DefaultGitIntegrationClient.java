package com.org.dos.support.integration.git.client;

import com.org.dos.support.integration.git.dto.GitCommitDto;
import com.org.dos.support.integration.git.dto.GitPullRequestDto;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Clean Phase 2 stub implementation for Git association.
 * Traceability: FR-24
 */
@Component
public class DefaultGitIntegrationClient implements GitIntegrationClient {

    @Override
    public List<GitCommitDto> getAssociatedCommits(String ticketNumber) {
        return List.of(
                new GitCommitDto("a1b2c3d4", "fix: resolve issue reported in " + ticketNumber, "dev@dos.local", Instant.now())
        );
    }

    @Override
    public List<GitPullRequestDto> getAssociatedPullRequests(String ticketNumber) {
        return List.of(
                new GitPullRequestDto(42, "Fix for " + ticketNumber, "MERGED", "https://github.com/dos/repo/pull/42")
        );
    }
}
