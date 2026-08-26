# Copilot instructions for RefactorAI

Full context lives in [README.md](../README.md) — read that first for stack, API shape, and
how to run things. If you're setting this repo up for the first time against a real Copilot
seat, see [SETUP.md](../SETUP.md) instead. This file is the short list of things that aren't
obvious from the code.

## Never commit secrets

This repo had a real private key and a hardcoded DB password removed from it before it went
public (see [SETUP.md](../SETUP.md) for the full story). The root `.gitignore` blocks
`*.pem`, `*.key`, and `.env*` — don't work around it. Config values that look like credentials
(`planner.copilot.github-token`, DB passwords, etc.) must stay as env-var references
(`${GITHUB_TOKEN}` style) in committed config files, never literal values.

## Project shape

- `backend/` — Spring Boot 3.3 / Java 21. `frontend/` — React 19 + Vite.
- Static analysis (JavaParser, jdeps) is deterministic and lives in `backend/.../analysis/`.
  Don't route analysis logic through the AI planner — the planner only ever *consumes* the
  already-computed `AnalysisResult`, never re-derives it.
- The AI planner is a swap point: `AiPlannerClient` is the interface,
  `LocalHeuristicPlannerClient` is the default (no external calls, unit-tested),
  `CopilotSdkPlannerClient` is the real Copilot SDK implementation. Changing planner behavior
  means changing one of these two classes, not the controller.

## Working with `CopilotSdkPlannerClient`

This is real, verified code against `com.github:copilot-sdk-java:1.0.12-preview.0` — not
guessed from training data. Two non-obvious constraints to preserve if you touch it:

- `CopilotSession.sendAndWait(MessageOptions)` has its own internal 60s timeout independent of
  any outer future/timeout you set. Always use the `sendAndWait(MessageOptions, long)` overload
  and pass an explicit seconds value (currently wired to `planner.copilot.timeout-seconds`).
- The session is deliberately locked to `SessionConfig.setAvailableTools(List.of())`. The full
  analysis graph is already embedded in the prompt text, so the model never needs file/shell
  tools to do this job — giving it tools caused it to write a stray session-state file
  unprompted in early testing. Don't re-enable tool access without a specific reason.
- Before trusting *any* Copilot SDK method that isn't already used in this file: verify it
  against the actual installed jar (`mvn dependency:get` + `javap`, or the SDK's own README),
  not against general knowledge of "how Copilot APIs usually work." This SDK is public preview
  and has real gaps between documented and shipped behavior.

## Data handling

Before running the Copilot-backed planner (`planner.provider=copilot`) against a real,
proprietary repo, confirm with your org's Copilot admin what data retention / model-routing
policy applies — the full analysis graph gets sent through Copilot once that provider is
active. Default to the local heuristic planner for anything you haven't gotten that
confirmation for yet.

## Deploying

`terraform/` deploys this to AWS (ECS Fargate + ALB for the backend, S3 + CloudFront for the
frontend) — see [terraform/README.md](../terraform/README.md). `backend/Dockerfile` builds the
backend image; it installs the GitHub Copilot CLI too, so the same image works whether
`planner_provider` is `local` or `copilot`. The ALB health check depends on
`spring-boot-starter-actuator`'s `/actuator/health` endpoint (in `backend/pom.xml`) — don't
remove that dependency without updating `terraform/ecs.tf`'s health check path too.

## Tests

`cd backend && mvn test` — covers the JavaParser analyzer against a small fixture Spring
project written inline at test time (see `JavaSourceAnalyzerTest.writeFixture`, a `@TempDir`
— there is no checked-in sample source tree) and the local planner's clustering logic. Run
this after any change under `backend/`.
