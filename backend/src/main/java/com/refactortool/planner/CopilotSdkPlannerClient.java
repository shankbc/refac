package com.refactortool.planner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.copilot.CopilotClient;
import com.github.copilot.CopilotSession;
import com.github.copilot.generated.AssistantMessageEvent;
import com.github.copilot.rpc.CopilotClientOptions;
import com.github.copilot.rpc.MessageOptions;
import com.github.copilot.rpc.PermissionHandler;
import com.github.copilot.rpc.SessionConfig;
import com.github.copilot.rpc.SystemMessageConfig;
import com.refactortool.analysis.model.AnalysisResult;
import com.refactortool.analysis.model.InfraSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Real adapter for the GitHub Copilot SDK for Java (com.github:copilot-sdk-java, public
 * preview). Verified against the actual published jar — not guessed from documentation —
 * via {@code mvn dependency:get} + {@code javap} on 2026-08-25. See {@code pom.xml} for
 * the dependency and a link to the current SDK docs.
 *
 * <p>The SDK does not call a cloud API directly: it spawns and talks to the separate
 * <b>GitHub Copilot CLI</b> process (v1.0.55-5+), which must be installed, on {@code PATH}
 * (or pointed at via {@code planner.copilot.cli-path}), and authenticated — either
 * interactively ({@code copilot} then the {@code /login} slash command) or by supplying a
 * GitHub token with Copilot access via {@code planner.copilot.github-token}.
 *
 * <p>Activate with {@code planner.provider=copilot}. Falls back to
 * {@link LocalHeuristicPlannerClient} when unset.
 *
 * <p>Before pointing this at a real proprietary repo: confirm with your org's Copilot
 * admin (Business/Enterprise tier) what data retention and model-routing policies apply,
 * since the repo's analysis graph (and, from v1 onward, diagrams) will pass through Copilot.
 */
@Component
@ConditionalOnProperty(name = "planner.provider", havingValue = "copilot")
public class CopilotSdkPlannerClient implements AiPlannerClient {

    private static final Logger log = LoggerFactory.getLogger(CopilotSdkPlannerClient.class);

    private final String model;
    private final String githubToken;
    private final String cliPath;
    private final long timeoutSeconds;
    private final ObjectMapper objectMapper;

    public CopilotSdkPlannerClient(
            @Value("${planner.copilot.model:claude-sonnet-4.5}") String model,
            @Value("${planner.copilot.github-token:${GITHUB_TOKEN:}}") String githubToken,
            @Value("${planner.copilot.cli-path:}") String cliPath,
            @Value("${planner.copilot.timeout-seconds:120}") long timeoutSeconds,
            ObjectMapper objectMapper) {
        this.model = model;
        this.githubToken = githubToken;
        this.cliPath = cliPath;
        this.timeoutSeconds = timeoutSeconds;
        this.objectMapper = objectMapper;
    }

    @Override
    public String generateRefactorPlan(AnalysisResult analysisResult, String userInstructions) {
        String prompt = PlannerPrompts.buildPrompt(objectMapper, "Static analysis graph (JSON)", analysisResult, userInstructions);
        return runSession(PlannerPrompts.REFACTOR_PLAN_SYSTEM_PROMPT, prompt);
    }

    @Override
    public String generateAwsTerraformPlan(InfraSummary infraSummary, String userInstructions) {
        String prompt = PlannerPrompts.buildPrompt(objectMapper, "Infra repo inventory (JSON)", infraSummary, userInstructions);
        return runSession(PlannerPrompts.AWS_TERRAFORM_SYSTEM_PROMPT, prompt);
    }

    private String runSession(String systemPrompt, String userPrompt) {
        CopilotClientOptions options = new CopilotClientOptions();
        if (githubToken != null && !githubToken.isBlank()) {
            options.setGitHubToken(githubToken);
        }
        if (cliPath != null && !cliPath.isBlank()) {
            options.setCliPath(cliPath);
        }

        try (CopilotClient client = new CopilotClient(options)) {
            client.start().get(timeoutSeconds, TimeUnit.SECONDS);
            log.info("Copilot CLI runtime started (model={})", model);

            // Report-only session: all the context the model needs is already embedded in the
            // prompt text, so it has no legitimate need for file/shell tools. Locking
            // availableTools to empty prevents it from writing files or running commands
            // (it wrote a session-state file on its own initiative during testing with
            // APPROVE_ALL + full tool access).
            SessionConfig sessionConfig = new SessionConfig()
                    .setOnPermissionRequest(PermissionHandler.APPROVE_ALL)
                    .setModel(model)
                    .setAvailableTools(List.of())
                    .setSystemMessage(new SystemMessageConfig().setContent(systemPrompt));

            try (CopilotSession session = client.createSession(sessionConfig).get(timeoutSeconds, TimeUnit.SECONDS)) {
                // Don't trust sendAndWait's own returned event for long responses: there are
                // filed SDK issues about it resolving prematurely (e.g. github/copilot-sdk#1275).
                // Confirmed empirically that even capturing the *latest* AssistantMessageEvent
                // (overwrite, matching the SDK's own quick-start sample) still comes back
                // truncated at the start — meaning, for long responses, each AssistantMessageEvent
                // apparently carries one fragment of the full answer rather than a cumulative
                // snapshot, so the fragments must be concatenated in firing order, not replaced.
                AtomicReference<String> accumulated = new AtomicReference<>("");
                AtomicInteger eventCount = new AtomicInteger(0);
                try (var subscription = session.on(AssistantMessageEvent.class, event -> {
                    String fragment = event.getData().content();
                    int n = eventCount.incrementAndGet();
                    log.info("AssistantMessageEvent #{}: {} chars, phase={}, chunkIndex={}, chunkCount={}",
                            n, fragment == null ? -1 : fragment.length(),
                            event.getData().phase(), event.getData().chunkIndex(), event.getData().chunkCount());
                    if (fragment != null && !fragment.isEmpty()) {
                        accumulated.updateAndGet(prev -> prev + fragment);
                    }
                })) {
                    session.sendAndWait(new MessageOptions().setPrompt(userPrompt), timeoutSeconds * 1000L)
                            .get(timeoutSeconds + 10, TimeUnit.SECONDS);
                }
                log.info("Copilot session done: {} AssistantMessageEvent(s), {} total chars accumulated",
                        eventCount.get(), accumulated.get().length());
                String result = accumulated.get();
                if (result.isBlank()) {
                    throw new IllegalStateException("Copilot session completed but no assistant message was captured");
                }
                return result;
            }
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Copilot SDK session failed: " + e.getMessage() + ". Checklist: (1) GitHub Copilot CLI " +
                    "1.0.55-5+ installed and on PATH, or planner.copilot.cli-path set; (2) authenticated — " +
                    "either run `copilot` once and use the /login slash command interactively, or set " +
                    "planner.copilot.github-token / GITHUB_TOKEN to a token with Copilot access; (3) an active " +
                    "GitHub Copilot subscription on that account. Set planner.provider=local to fall back to " +
                    "the heuristic planner in the meantime.",
                    e);
        }
    }
}
