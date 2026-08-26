package com.refactortool.planner;

import com.refactortool.analysis.model.AnalysisResult;
import com.refactortool.analysis.model.InfraSummary;

/**
 * Produces reports from structured, already-computed analysis output plus free-text user
 * instructions. Kept as an interface so the AI backend (local heuristic today, GitHub Copilot
 * SDK for Java once wired in) is swappable via the {@code planner.provider} config property
 * without touching the analysis pipeline or the web layer.
 */
public interface AiPlannerClient {

    String generateRefactorPlan(AnalysisResult analysisResult, String userInstructions);

    /**
     * Given an infra repo's file inventory + content (Terraform/Kubernetes/Helm/Docker), propose
     * an equivalent AWS architecture (as a diagram) and generate the Terraform to provision it.
     * Requires real reasoning about unfamiliar deployment shapes — the local heuristic planner
     * cannot do this meaningfully and says so rather than fabricating infrastructure code.
     */
    String generateAwsTerraformPlan(InfraSummary infraSummary, String userInstructions);
}
