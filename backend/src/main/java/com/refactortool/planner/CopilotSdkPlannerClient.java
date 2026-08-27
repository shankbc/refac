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

    private static final String SYSTEM_PROMPT = """
            You are a microservice decomposition assistant helping refactor a Java/Spring \
            monolith. You will be given a JSON-encoded static-analysis graph (API endpoints, \
            Spring bean dependencies via constructor/field injection, JPA entities and their \
            relations, and package-level jdeps edges) plus free-text instructions from the \
            engineer requesting the decomposition. The JSON may also include an "infraSummary" \
            field — a shallow file inventory (not deep analysis) of a *separate* infrastructure \
            repo (Terraform/Kubernetes/Helm/Docker/CI config), since infra often lives apart \
            from application code. It will be null if no infra repo was supplied — don't assume \
            one exists. When present, let it inform your migration sequence (e.g. note whether \
            existing IaC/CI already has per-module structure worth reusing) but don't invent \
            infra details beyond the file list given.

            Produce a markdown report titled "# Refactor Plan — <repo name>" (not "Decomposition
            Report" — the product calls this a refactor plan), with these sections in order:

            1. A short executive summary (3-5 sentences, not a bullet dump).
            2. An architecture diagram as a ```mermaid fenced code block (flowchart LR), one \
               node per proposed service, with edges labeled by the coupling they replace \
               (e.g. "OrderService -> InventoryService" or "Order -[ManyToOne]-> Customer").
            3. A concise summary table of proposed services: columns for service name, bean/ \
               entity/endpoint counts, and a one-sentence rationale each — not a full listing \
               of every bean or endpoint (the caller already has that from static analysis).
            4. Coupling and shared-table risks that cross your proposed boundaries, briefly.
            5. A strangler-fig migration sequence.

            Keep the whole report skimmable — prefer the diagram and tables over long prose \
            or code listings. Where the engineer's instructions conflict with your own default \
            judgment, follow their instructions and say so explicitly. Do not write or edit any \
            files, and do not generate actual refactored source code — this is a planning \
            report only, not a code-generation task.
            """;

    private static final String AWS_TERRAFORM_SYSTEM_PROMPT = """
            You are an AWS infrastructure assistant. You will be given a JSON-encoded inventory \
            of an infrastructure repo — file paths categorized as Terraform/Kubernetes-or-Helm/ \
            Docker, plus the *full content* of those deployment-relevant files (not CI config, \
            which isn't included) — plus free-text instructions from the engineer.

            The existing infra is likely a local development setup (e.g. Kind, Docker Compose) \
            rather than a real cloud deployment. Your job is to propose what this should become \
            as real AWS infrastructure, and generate the Terraform to provision it.

            Produce a markdown report with these sections, in this order:

            1. A short executive summary: what you found, and the target AWS shape in 3-5 \
               sentences.
            2. A target architecture diagram. This is required, not optional, and MUST be a \
               fenced code block whose opening line is exactly three backticks followed by the \
               word mermaid and nothing else (` ```mermaid `), containing a Mermaid \
               `architecture-beta` diagram (not `flowchart`) of the proposed AWS resources and \
               how they connect. Do not describe the architecture only in prose or as a plain \
               list — the diagram block itself must be present. Map each existing component (by \
               name from the files given) to its AWS equivalent — don't invent components that \
               aren't implied by the input.

               Syntax rules for architecture-beta (this is a stricter grammar than flowchart —
               follow it exactly):
               - `group {id}({icon})[{Label}]` for containers (e.g. the VPC, a subnet); nest with \
                 `in {parentId}`.
               - `service {id}({icon})[{Label}]` for each resource, optionally `in {groupId}`.
               - `{groupId}` in an `in {groupId}` clause — on either a `group` or a `service` \
                 line — MUST be an id declared with `group`, never another `service`. A service \
                 can never contain another service. This is a real, common mistake: e.g. an ECS \
                 Fargate task is not "inside" the ECS Cluster service — both are peers inside the \
                 same subnet `group`. Wrong: `service fargate(...)[...] in ecs` (ecs is a \
                 service). Right: `service fargate(...)[...] in privateSubnet` (privateSubnet is \
                 a group), with `ecs` also declared `in privateSubnet` as a sibling.
               - Edges: `{id}:{SIDE} {arrow} {SIDE}:{id2}` where SIDE is T/B/L/R and arrow is \
                 `-->`, `<-->`, or `<--`. Every edge needs a side on both ends.

               Icon names — use `(aws:{name})` with ONLY these verified names, matched to the \
               real resource. If a resource doesn't fit any of these, use a generic built-in \
               instead: `(cloud)`, `(database)`, `(disk)`, `(internet)`, or `(server)` — never \
               invent an `aws:` name not in this list, unrecognized icons fail to render:
               vpc=amazon-vpc-virtual-private-cloud-vpc, internet-gateway=amazon-vpc-internet-gateway, \
               nat-gateway=amazon-vpc-nat-gateway, alb=aws-elastic-load-balancing-application-load-balancer, \
               nlb=aws-elastic-load-balancing-network-load-balancer, ecs=amazon-elastic-container-service, \
               fargate=aws-fargate, eks=amazon-elastic-kubernetes-service, ec2=amazon-ec2, lambda=aws-lambda, \
               rds=amazon-rds, dynamodb=amazon-dynamodb, elasticache=amazon-elasticache, \
               s3=amazon-simple-storage-service, amazon-mq=amazon-mq, sqs=amazon-simple-queue-service, \
               sns=amazon-simple-notification-service, msk=amazon-managed-streaming-for-apache-kafka, \
               iam=aws-identity-and-access-management, secrets-manager=aws-secrets-manager, \
               kms=aws-key-management-service, cognito=amazon-cognito, \
               certificate-manager=aws-certificate-manager, api-gateway=amazon-api-gateway, \
               route53=amazon-route-53, cloudwatch=amazon-cloudwatch, x-ray=aws-x-ray, \
               managed-grafana=amazon-managed-grafana, managed-prometheus=amazon-managed-service-for-prometheus

               Example: `service ecs(aws:amazon-elastic-container-service)[App] in privateSubnet`
            3. A component mapping table: existing component → proposed AWS service → why.
            4. Generated Terraform code: one ```hcl fenced code block per logical file, each \
               preceded by a "### `filename.tf`" heading (e.g. main.tf, variables.tf, rds.tf, \
               ecs.tf, networking.tf — organize however is idiomatic for the scope here, don't \
               force every category into existence if it isn't warranted). The code should be \
               plausible, internally consistent Terraform using standard AWS provider resources \
               — reference real resource types and arguments, not placeholders that don't exist.
            5. Notes on anything intentionally left out or simplified (e.g. "no VPN/Direct \
               Connect setup assumed", "IAM policies are permissive placeholders — tighten \
               before real use").

            Where the engineer's instructions conflict with your own default judgment, follow \
            their instructions and say so explicitly. Do not write or edit any files on this \
            machine — output the Terraform as code blocks in your response only.
            """;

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
        String prompt = buildPrompt("Static analysis graph (JSON)", analysisResult, userInstructions);
        return runSession(SYSTEM_PROMPT, prompt);
    }

    @Override
    public String generateAwsTerraformPlan(InfraSummary infraSummary, String userInstructions) {
        String prompt = buildPrompt("Infra repo inventory (JSON)", infraSummary, userInstructions);
        return runSession(AWS_TERRAFORM_SYSTEM_PROMPT, prompt);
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

    private String buildPrompt(String jsonSectionTitle, Object payload, String userInstructions) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            String instructions = (userInstructions == null || userInstructions.isBlank())
                    ? "(none provided)"
                    : userInstructions;
            return "## " + jsonSectionTitle + "\n```json\n" + json + "\n```\n\n" +
                    "## Engineer's instructions\n" + instructions + "\n";
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize payload for the Copilot prompt", e);
        }
    }
}
