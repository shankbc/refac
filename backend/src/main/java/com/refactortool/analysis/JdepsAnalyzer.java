package com.refactortool.analysis;

import com.refactortool.analysis.model.PackageDependency;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Best-effort package-level dependency cross-check via the JDK's {@code jdeps} tool.
 * Unlike {@link JavaSourceAnalyzer}, jdeps needs compiled {@code .class} files, so this
 * step tries the repo's own Maven/Gradle wrapper first and degrades gracefully (with a
 * warning surfaced to the caller) if no build output can be produced.
 */
@Component
public class JdepsAnalyzer {

    private static final Logger log = LoggerFactory.getLogger(JdepsAnalyzer.class);
    private static final Pattern EDGE_LINE =
            Pattern.compile("^\\s*(\\S+)\\s*->\\s*(\\S+)\\s+(\\S+.*)$");

    public record JdepsOutcome(List<PackageDependency> dependencies, List<String> warnings) {
    }

    public JdepsOutcome analyze(Path repoRoot) {
        List<String> warnings = new ArrayList<>();
        Path classesDir = locateOrBuildCompiledClasses(repoRoot, warnings);
        if (classesDir == null) {
            warnings.add("jdeps cross-check skipped: no compiled classes found and best-effort build did not " +
                    "produce any (no wrapper script, build failed, or build timed out). Bean-level graph from " +
                    "JavaParser is still complete.");
            return new JdepsOutcome(List.of(), warnings);
        }

        try {
            List<String> lines = runJdeps(classesDir);
            List<PackageDependency> deps = parseJdepsOutput(lines);
            return new JdepsOutcome(deps, warnings);
        } catch (IOException | InterruptedException e) {
            Thread.currentThread().interrupt();
            warnings.add("jdeps invocation failed: " + e.getMessage());
            return new JdepsOutcome(List.of(), warnings);
        }
    }

    private Path locateOrBuildCompiledClasses(Path repoRoot, List<String> warnings) {
        Path mavenClasses = repoRoot.resolve("target/classes");
        if (Files.isDirectory(mavenClasses) && hasClassFiles(mavenClasses)) return mavenClasses;

        Path gradleClasses = repoRoot.resolve("build/classes/java/main");
        if (Files.isDirectory(gradleClasses) && hasClassFiles(gradleClasses)) return gradleClasses;

        Path mvnw = repoRoot.resolve(isWindows() ? "mvnw.cmd" : "mvnw");
        if (Files.isExecutable(mvnw) || Files.isRegularFile(mvnw)) {
            BuildOutcome outcome = runBuildCommand(repoRoot, mvnw.toAbsolutePath().toString(), "compile", "-DskipTests");
            if (outcome.success() && Files.isDirectory(mavenClasses) && hasClassFiles(mavenClasses)) {
                return mavenClasses;
            }
            warnings.add("Found mvnw but the best-effort 'compile' run did not produce target/classes."
                    + formatFailureTail(outcome));
            return null;
        }

        Path gradlew = repoRoot.resolve(isWindows() ? "gradlew.bat" : "gradlew");
        if (Files.isExecutable(gradlew) || Files.isRegularFile(gradlew)) {
            BuildOutcome outcome = runBuildCommand(repoRoot, gradlew.toAbsolutePath().toString(), "compileJava");
            if (outcome.success() && Files.isDirectory(gradleClasses) && hasClassFiles(gradleClasses)) {
                return gradleClasses;
            }
            warnings.add("Found gradlew but the best-effort 'compileJava' run did not produce build/classes."
                    + formatFailureTail(outcome));
            return null;
        }

        warnings.add("No mvnw/gradlew found in repo root; cannot compile for jdeps without the repo's own build tool.");
        return null;
    }

    private boolean hasClassFiles(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.anyMatch(p -> p.toString().endsWith(".class"));
        } catch (IOException e) {
            return false;
        }
    }

    private record BuildOutcome(boolean success, List<String> output, String timeoutOrExceptionMessage) {
    }

    private BuildOutcome runBuildCommand(Path repoRoot, String... command) {
        try {
            ProcessBuilder pb = new ProcessBuilder(command)
                    .directory(repoRoot.toFile())
                    .redirectErrorStream(true);
            Process process = pb.start();
            List<String> output = drain(process);
            boolean finished = process.waitFor(180, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                log.warn("Best-effort build of {} timed out after 180s", repoRoot);
                return new BuildOutcome(false, output, "timed out after 180s");
            }
            return new BuildOutcome(process.exitValue() == 0, output, null);
        } catch (IOException | InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Best-effort build of {} failed: {}", repoRoot, e.getMessage());
            return new BuildOutcome(false, List.of(), e.getMessage());
        }
    }

    /** Last few non-blank lines of a failed build's output, so users can see *why* jdeps was skipped. */
    private String formatFailureTail(BuildOutcome outcome) {
        if (outcome.success()) return "";
        StringBuilder sb = new StringBuilder();
        if (outcome.timeoutOrExceptionMessage() != null) {
            sb.append(" Reason: ").append(outcome.timeoutOrExceptionMessage()).append(".");
        }
        // Maven's failure output is mostly generic "-> [Help 1] / re-run with -X" boilerplate;
        // the actual root cause is usually one or two [ERROR] lines before that. Filter the
        // boilerplate out rather than just taking the tail, which tends to catch only the footer.
        List<String> errorLines = outcome.output().stream()
                .filter(l -> l.contains("[ERROR]") || l.contains("error:"))
                .map(l -> l.replaceFirst("^\\[ERROR]\\s*", "").trim())
                .filter(l -> !l.isEmpty())
                .filter(l -> !l.startsWith("->"))
                .filter(l -> !l.contains("Re-run Maven"))
                .filter(l -> !l.contains("full stack trace"))
                .filter(l -> !l.contains("please read the following articles"))
                .filter(l -> !l.matches("\\[Help \\d+].*"))
                .distinct()
                .limit(6)
                .toList();
        if (!errorLines.isEmpty()) {
            sb.append(" Build error:\n```\n").append(String.join("\n", errorLines)).append("\n```");
        }
        return sb.toString();
    }

    private List<String> runJdeps(Path classesDir) throws IOException, InterruptedException {
        String javaHome = System.getProperty("java.home");
        String jdepsBin = javaHome + (isWindows() ? "\\bin\\jdeps.exe" : "/bin/jdeps");

        ProcessBuilder pb = new ProcessBuilder(jdepsBin, "-verbose:class", "-recursive", classesDir.toString())
                .redirectErrorStream(true);
        Process process = pb.start();
        List<String> lines = drain(process);
        process.waitFor(60, TimeUnit.SECONDS);
        return lines;
    }

    private List<String> drain(Process process) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) lines.add(line);
        }
        return lines;
    }

    private List<PackageDependency> parseJdepsOutput(List<String> lines) {
        List<PackageDependency> deps = new ArrayList<>();
        for (String line : lines) {
            Matcher m = EDGE_LINE.matcher(line);
            if (!m.matches()) continue;
            String from = packageOf(m.group(1));
            String to = packageOf(m.group(2));
            if (from.isEmpty() || to.isEmpty() || from.equals(to)) continue;
            if (to.startsWith("java.") || to.startsWith("javax.") || to.startsWith("jdk.")) continue;
            deps.add(new PackageDependency(from, to));
        }
        return deps;
    }

    private String packageOf(String classRef) {
        String cls = classRef.trim();
        int dot = cls.lastIndexOf('.');
        return dot >= 0 ? cls.substring(0, dot) : "";
    }

    private boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
