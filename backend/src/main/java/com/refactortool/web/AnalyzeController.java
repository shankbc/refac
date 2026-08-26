package com.refactortool.web;

import com.refactortool.analysis.InfraAnalyzer;
import com.refactortool.analysis.JavaSourceAnalyzer;
import com.refactortool.analysis.JdepsAnalyzer;
import com.refactortool.analysis.model.AnalysisResult;
import com.refactortool.analysis.model.InfraSummary;
import com.refactortool.repo.RepoAcquisitionService;
import com.refactortool.web.dto.AnalyzeRequest;
import com.refactortool.web.dto.ErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;

@RestController
@RequestMapping("/api")
public class AnalyzeController {

    private final RepoAcquisitionService repoAcquisitionService;
    private final JavaSourceAnalyzer javaSourceAnalyzer;
    private final JdepsAnalyzer jdepsAnalyzer;
    private final InfraAnalyzer infraAnalyzer;

    public AnalyzeController(RepoAcquisitionService repoAcquisitionService,
                              JavaSourceAnalyzer javaSourceAnalyzer,
                              JdepsAnalyzer jdepsAnalyzer,
                              InfraAnalyzer infraAnalyzer) {
        this.repoAcquisitionService = repoAcquisitionService;
        this.javaSourceAnalyzer = javaSourceAnalyzer;
        this.jdepsAnalyzer = jdepsAnalyzer;
        this.infraAnalyzer = infraAnalyzer;
    }

    @PostMapping("/analyze")
    public AnalysisResult analyze(@RequestBody AnalyzeRequest request) {
        var resolved = repoAcquisitionService.resolve(request.repoUrl(), request.repoPath());
        AnalysisResult javaAnalysis = javaSourceAnalyzer.analyze(resolved.root(), resolved.name());
        JdepsAnalyzer.JdepsOutcome jdepsOutcome = jdepsAnalyzer.analyze(resolved.root());

        List<String> combinedWarnings = new ArrayList<>(javaAnalysis.warnings());
        combinedWarnings.addAll(jdepsOutcome.warnings());

        InfraSummary infraSummary = resolveInfraSummary(request, resolved);

        return new AnalysisResult(
                javaAnalysis.repoName(),
                javaAnalysis.javaFilesScanned(),
                javaAnalysis.apiEndpoints(),
                javaAnalysis.beans(),
                javaAnalysis.beanDependencies(),
                javaAnalysis.entities(),
                javaAnalysis.entityRelations(),
                jdepsOutcome.dependencies(),
                combinedWarnings,
                infraSummary
        );
    }

    /**
     * A separate infra repo is genuinely optional — not every org keeps infra and app code
     * together — but when the caller doesn't point at one explicitly, scan the app repo itself
     * for infra files too, rather than requiring the user to re-supply the same repo they just
     * gave for app analysis. It's a cheap file-walk against a directory already resolved, not an
     * extra clone (see InfraAnalyzer). Suppressed to null if that scan finds nothing, so plain
     * code-only repos don't get a pointless all-zero infra section.
     */
    private InfraSummary resolveInfraSummary(AnalyzeRequest request, RepoAcquisitionService.ResolvedRepo resolvedAppRepo) {
        boolean hasExplicitInfraInput = (request.infraRepoUrl() != null && !request.infraRepoUrl().isBlank())
                || (request.infraRepoPath() != null && !request.infraRepoPath().isBlank());

        if (hasExplicitInfraInput) {
            var resolvedInfra = repoAcquisitionService.resolve(request.infraRepoUrl(), request.infraRepoPath());
            return infraAnalyzer.analyze(resolvedInfra.root(), resolvedInfra.name());
        }

        InfraSummary autoDetected = infraAnalyzer.analyze(resolvedAppRepo.root(), resolvedAppRepo.name());
        boolean foundAnything = !autoDetected.terraformFiles().isEmpty()
                || !autoDetected.kubernetesOrHelmFiles().isEmpty()
                || !autoDetected.dockerFiles().isEmpty()
                || !autoDetected.ciConfigFiles().isEmpty();
        return foundAnything ? autoDetected : null;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleBadRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse(e.getMessage()));
    }
}
