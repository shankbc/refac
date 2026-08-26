package com.refactortool.web.dto;

/**
 * Exactly one of repoUrl / repoPath should be set for the app repo. infraRepoUrl / infraRepoPath
 * are both optional — many orgs keep infrastructure (Terraform, Helm, Dockerfiles, CI config) in
 * a separate repo from the application code, so this isn't assumed to be the same repo.
 */
public record AnalyzeRequest(String repoUrl, String repoPath, String infraRepoUrl, String infraRepoPath) {
}
