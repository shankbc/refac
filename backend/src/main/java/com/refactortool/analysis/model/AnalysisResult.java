package com.refactortool.analysis.model;

import java.util.List;

/** The full structured graph produced by deterministic (non-AI) static analysis of a repo. */
public record AnalysisResult(
        String repoName,
        int javaFilesScanned,
        List<ApiEndpoint> apiEndpoints,
        List<BeanNode> beans,
        List<BeanDependency> beanDependencies,
        List<EntityInfo> entities,
        List<EntityRelation> entityRelations,
        List<PackageDependency> packageDependencies,
        List<String> warnings,
        /** Null when no infra repo was supplied — it's optional, not every org keeps infra and app together. */
        InfraSummary infraSummary
) {
}
