package com.refactortool.analysis;

import com.refactortool.analysis.model.InfraFileContent;
import com.refactortool.analysis.model.InfraSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Best-effort file-level inventory of an infrastructure repo (Terraform/Helm/Kubernetes/
 * Docker/CI config), kept deliberately shallow — see {@link InfraSummary} for why. Also reads
 * full content for the deployment-relevant categories (terraform/k8s-helm/docker), capped in
 * size, so a planner has enough to reason about the real deployment shape rather than guessing
 * from filenames alone.
 */
@Component
public class InfraAnalyzer {

    private static final Set<String> SKIP_DIR_NAMES = Set.of(
            "target", "build", "node_modules", ".git", "out", ".idea", ".mvn", "dist", ".terraform");

    private static final long MAX_SINGLE_FILE_BYTES = 100_000;
    private static final long MAX_TOTAL_CONTENT_BYTES = 300_000;

    private static final Logger log = LoggerFactory.getLogger(InfraAnalyzer.class);

    public InfraSummary analyze(Path repoRoot, String repoName) {
        List<String> terraform = new ArrayList<>();
        List<String> k8sOrHelm = new ArrayList<>();
        List<String> docker = new ArrayList<>();
        List<String> ci = new ArrayList<>();
        List<String> other = new ArrayList<>();
        int scanned = 0;

        try (Stream<Path> walk = Files.walk(repoRoot)) {
            List<Path> files = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        for (Path part : repoRoot.relativize(p)) {
                            if (SKIP_DIR_NAMES.contains(part.toString())) return false;
                        }
                        return true;
                    })
                    .toList();

            for (Path p : files) {
                scanned++;
                String rel = repoRoot.relativize(p).toString().replace('\\', '/');
                String name = p.getFileName().toString();
                String lower = name.toLowerCase(java.util.Locale.ROOT);

                if (lower.endsWith(".tf") || lower.endsWith(".tfvars")) {
                    terraform.add(rel);
                } else if (rel.contains(".github/workflows/") || lower.equals("jenkinsfile")
                        || rel.contains(".gitlab-ci") || lower.endsWith(".gitlab-ci.yml")) {
                    ci.add(rel);
                } else if (lower.equals("dockerfile") || lower.startsWith("dockerfile.")
                        || lower.equals("docker-compose.yml") || lower.equals("docker-compose.yaml")
                        || lower.equals("compose.yml") || lower.equals("compose.yaml")) {
                    docker.add(rel);
                } else if ((lower.endsWith(".yaml") || lower.endsWith(".yml"))
                        && (rel.contains("k8s") || rel.contains("kubernetes") || rel.contains("helm")
                                || lower.equals("chart.yaml") || lower.equals("values.yaml"))) {
                    k8sOrHelm.add(rel);
                } else {
                    other.add(rel);
                }
            }
        } catch (IOException e) {
            throw new RuntimeException("Failed to walk infra repo at " + repoRoot, e);
        }

        List<String> deploymentRelevant = new ArrayList<>();
        deploymentRelevant.addAll(terraform);
        deploymentRelevant.addAll(k8sOrHelm);
        deploymentRelevant.addAll(docker);
        List<InfraFileContent> contents = readContents(repoRoot, deploymentRelevant);

        return new InfraSummary(
                repoName, scanned,
                terraform.stream().sorted().collect(Collectors.toList()),
                k8sOrHelm.stream().sorted().collect(Collectors.toList()),
                docker.stream().sorted().collect(Collectors.toList()),
                ci.stream().sorted().collect(Collectors.toList()),
                other.stream().sorted().collect(Collectors.toList()),
                contents);
    }

    private List<InfraFileContent> readContents(Path repoRoot, List<String> relativePaths) {
        List<InfraFileContent> result = new ArrayList<>();
        long totalBytes = 0;
        for (String rel : relativePaths) {
            Path file = repoRoot.resolve(rel);
            try {
                long size = Files.size(file);
                if (size > MAX_SINGLE_FILE_BYTES) {
                    log.info("Skipping infra file content for {} ({} bytes > cap)", rel, size);
                    continue;
                }
                if (totalBytes + size > MAX_TOTAL_CONTENT_BYTES) {
                    log.info("Infra file content cap reached, skipping remaining files starting at {}", rel);
                    break;
                }
                String content = Files.readString(file);
                result.add(new InfraFileContent(rel, content));
                totalBytes += size;
            } catch (IOException e) {
                log.warn("Could not read infra file {}: {}", rel, e.getMessage());
            }
        }
        return result;
    }
}
