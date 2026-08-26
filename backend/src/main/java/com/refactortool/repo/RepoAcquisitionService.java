package com.refactortool.repo;

import org.eclipse.jgit.api.Git;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Resolves a repo reference (a local filesystem path, or a git clone URL) into a local
 * directory that the analysis stage can walk.
 */
@Service
public class RepoAcquisitionService {

    private static final Logger log = LoggerFactory.getLogger(RepoAcquisitionService.class);

    public record ResolvedRepo(Path root, String name) {
    }

    public ResolvedRepo resolve(String repoUrl, String repoPath) {
        if (repoPath != null && !repoPath.isBlank()) {
            Path path = Path.of(repoPath);
            if (!Files.isDirectory(path)) {
                throw new IllegalArgumentException("repoPath does not exist or is not a directory: " + repoPath);
            }
            return new ResolvedRepo(path, path.getFileName().toString());
        }

        if (repoUrl != null && !repoUrl.isBlank()) {
            return cloneRepo(repoUrl);
        }

        throw new IllegalArgumentException("Either repoUrl or repoPath must be provided");
    }

    private ResolvedRepo cloneRepo(String repoUrl) {
        try {
            Path tempDir = Files.createTempDirectory("refactor-tool-repo-");
            log.info("Cloning {} into {}", repoUrl, tempDir);
            try (Git ignored = Git.cloneRepository()
                    .setURI(repoUrl)
                    .setDirectory(tempDir.toFile())
                    .setDepth(1)
                    .call()) {
                // repo cloned; Git handle only needed for the clone call itself
            }
            String name = deriveRepoName(repoUrl);
            return new ResolvedRepo(tempDir, name);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to clone repo " + repoUrl + ": " + e.getMessage(), e);
        }
    }

    private String deriveRepoName(String repoUrl) {
        String trimmed = repoUrl.replaceAll("/+$", "");
        String last = trimmed.substring(trimmed.lastIndexOf('/') + 1);
        return last.endsWith(".git") ? last.substring(0, last.length() - 4) : last;
    }
}
