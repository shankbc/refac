package com.refactortool.analysis.model;

import java.util.List;

/**
 * Lightweight inventory of an optional, separate infrastructure repo — file categorization
 * only, not deep parsing (unlike the Java source analysis). Infra repos span too many
 * unrelated formats (Terraform, Helm, Kubernetes manifests, Dockerfiles, CI config) to analyze
 * the way JavaParser analyzes Java source; this just tells the planner what exists.
 */
public record InfraSummary(
        String repoName,
        int filesScanned,
        List<String> terraformFiles,
        List<String> kubernetesOrHelmFiles,
        List<String> dockerFiles,
        List<String> ciConfigFiles,
        List<String> otherFiles,
        /**
         * Full content of the terraform/kubernetesOrHelm/docker files above (not CI config or
         * "other" — those don't describe runtime deployment topology), capped in size — see
         * {@code InfraAnalyzer}. This is what actually lets a planner reason about the real
         * deployment shape rather than just filenames.
         */
        List<InfraFileContent> deploymentFileContents
) {
}
