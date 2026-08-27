# RefactorAI — MVP

## What this tool does

You give it a Java/Spring Boot project (a "monolith") — either a folder on your computer or a
link to a Git repository — and it:

1. **Scans the code** (plain code analysis, no AI) to find API endpoints, Spring beans
   (services/controllers/repositories), and database entities/relationships.
2. **Sends that summary to an AI planner** — either a simple built-in rule-based one, or a real
   GitHub Copilot session — which writes a *refactor plan*: how the monolith could be split
   into smaller services, what's risky about doing that, and in what order to do it.
3. **Shows you the plan** as a readable report with a diagram, in a web page.

It does **not** rewrite your code for you — it only produces a plan/report you read.

## Repo layout

| Folder | What it is |
|---|---|
| `backend/` | The engine (Java/Spring Boot). Scans code and talks to the AI planner. |
| `frontend/` | The web page you interact with (React). |
| `terraform/` | Infrastructure-as-code to deploy this to AWS — see [terraform/README.md](terraform/README.md). |
| `SETUP.md` | How to connect this to a real GitHub Copilot subscription (optional). |
| `.github/copilot-instructions.md` | Notes GitHub Copilot reads automatically when used in this repo. |

## Prerequisites — install these first

Open a terminal and run each "check" command below. If it prints a version number, you already
have that tool — skip to the next one.

| Tool | Check command | Need | Install from |
|---|---|---|---|
| Java (JDK) | `java -version` | `21` somewhere in the output | https://adoptium.net (pick version 21, "JDK") |
| Node.js | `node -v` | `v20` or higher | https://nodejs.org (pick the **LTS** button) |
| Git | `git --version` | any recent version | https://git-scm.com/downloads |

You do **not** need to install Maven separately — this repo includes a wrapper script
(`backend/mvnw` / `backend/mvnw.cmd`) that downloads the right version automatically the first
time you use it.

## Getting it running (first time, step by step)

You'll have **two terminal windows open at once** — one for the backend, one for the frontend.
On Windows, use Git Bash or PowerShell; on macOS, use Terminal.

### 1. Get the code

If you were given a zip file: unzip it anywhere (e.g. your Desktop). If you're cloning from Git:

```bash
git clone <the-repo-url>
cd <the-folder-it-created>
```

### 2. Start the backend — **Terminal 1**

```bash
cd backend
./mvnw spring-boot:run
```

(Windows without Git Bash: `.\mvnw.cmd spring-boot:run`)

The first run downloads some files and takes a minute or two. Wait until you see a line like
`Started RefactorToolApplication` — that means it's ready. **Leave this window open**; closing
it stops the server. This runs the built-in rule-based planner on port `8080` — no GitHub
Copilot account needed yet.

### 3. Start the frontend — **Terminal 2** (a *second*, separate window)

```bash
cd frontend
npm install
npm run dev
```

`npm install` only needs to happen once (or after the code changes) and can take a minute.
Wait for a line showing a URL, usually `http://localhost:5173`.

### 4. Open it in your browser

Go to **http://localhost:5173**.

### 5. Point it at the backend you started

Near the top of the page there's an **API** field, pre-filled with `http://localhost:8081/api`.
That port (`8081`) is the convention for a *Copilot-connected* backend (see [SETUP.md](SETUP.md)) —
since step 2 started the plain version on port `8080`, **change that field to**
`http://localhost:8080/api` before continuing. (If you skip this, the next step will fail with
a network error.)

### 6. Try it

- **Repo path or URL**: point it at any Java/Spring Boot project — a folder path on your
  computer, or a public Git repository URL. Don't have one handy? Search GitHub for a small
  public "spring boot sample" project and paste its URL.
- Click **Analyze**. This reads through the code — takes a few seconds.
- Click **Generate refactor plan**. This asks the AI planner to write the report.
- Read the result.

## Troubleshooting

**`mvnw: command not found` or `Permission denied`**
Make sure you're inside the `backend` folder when you run it. On macOS/Linux, the script also
needs execute permission the first time: run `chmod +x mvnw`, then try again.

**"Port 8080 already in use"**
Something else on your machine is already using that port — usually a backend from an earlier
attempt that's still running. Find that terminal window and close it (or stop the process),
then retry.

**Frontend loads, but "Analyze" fails with a network/connection error**
Almost always means either (a) the backend from step 2 isn't running or hasn't finished
starting — check that terminal for errors — or (b) the **API** field (step 5) doesn't match the
port the backend is actually running on.

**`npm install` fails**
Confirm `node -v` shows 20 or higher. If it does and it still fails, delete the
`frontend/node_modules` folder and run `npm install` again.

**Backend won't start / Java version errors**
Run `java -version`. If it doesn't say 21, you likely have more than one Java version installed
and the wrong one is active on your `PATH` — ask a teammate to help point `JAVA_HOME` at a
Java 21 install.

## Connecting to a real GitHub Copilot (optional)

Everything above uses the built-in rule-based planner — free, no account needed, works offline.
To have the tool use a real GitHub Copilot subscription instead (smarter, more detailed plans),
follow the separate guide: [SETUP.md](SETUP.md).

## Running the automated tests

```bash
cd backend
./mvnw test
```

Should finish with `BUILD SUCCESS`. Run this after changing any backend code, before considering
a change done.

## Deploying to AWS

See [`terraform/README.md`](terraform/README.md) for infrastructure-as-code that deploys this
app to AWS, and what it costs to run.

---

## Technical reference

The rest of this document is for once you're comfortable with the basics above, or when you're
changing how the tool itself works.

### Stack

- **Backend**: Spring Boot 3.3 / Java 21, in `backend/`
- **Frontend**: React 19 + Vite, in `frontend/`
- **Static analysis**: [JavaParser](https://javaparser.org/) (syntactic — no symbol resolution
  against the target repo's classpath) for the API surface, bean dependency graph, and JPA
  entity/relation graph; `jdeps` as a best-effort package-level cross-check (needs compiled
  classes — see below)
- **Report output**: a concise summary table + a rendered [Mermaid](https://mermaid.js.org/)
  architecture diagram (via `mermaid` + `react-markdown`/`remark-gfm` on the frontend), not a
  full endpoint/bean dump — the analysis tables already show that detail.

### AI planner: swappable across providers

The brief calls for the **GitHub Copilot SDK for Java** (public preview). Initially I couldn't
confirm that SDK's actual API surface from training knowledge alone, so rather than guess at
method calls that might not compile, I verified it directly: pulled the real jar from Maven
Central (`mvn dependency:get`), inspected it with `javap`, and cross-checked against the raw
(non-summarized) SDK README. It's real, GA as of June 2026, and now genuinely wired in.

- [`AiPlannerClient`](backend/src/main/java/com/refactortool/planner/AiPlannerClient.java) —
  the swap point.
- [`LocalHeuristicPlannerClient`](backend/src/main/java/com/refactortool/planner/LocalHeuristicPlannerClient.java) —
  **active by default.** Rule-based, no external AI call: clusters beans/entities by package,
  flags cross-cluster bean dependencies and entity relations as coupling/shared-table risk,
  and orders a naive strangler-fig migration sequence. Fully working and unit-tested.
- [`CopilotSdkPlannerClient`](backend/src/main/java/com/refactortool/planner/CopilotSdkPlannerClient.java) —
  **real implementation** against `com.github:copilot-sdk-java:1.0.12-preview.0`. Compiles,
  passes the test suite, and **verified working end-to-end against a live session** (real
  auth, real model, real report) on 2026-08-25 using a fixture Java/Spring project. One gotcha
  found and fixed along the way: `CopilotSession.sendAndWait(MessageOptions)` has its own
  internal 60s timeout independent of any outer future timeout — use the
  `sendAndWait(MessageOptions, long)` overload to control it (see
  `planner.copilot.timeout-seconds`, default 180s).

  **Permission note**: in initial testing with `PermissionHandler.APPROVE_ALL` and full tool
  access, the agent wrote a session-state file on its own initiative — harmless here, but not
  what you want against a real repo. Since the full analysis graph is already embedded in the
  prompt text, the model never actually needs file/shell tools to do this job, so the session
  now locks `SessionConfig.setAvailableTools(List.of())` — no tools at all, pure text in/out.
  Re-verified live after the change: same report quality, no file-write side effect.
- [`OpenAiPlannerClient`](backend/src/main/java/com/refactortool/planner/OpenAiPlannerClient.java) —
  a second real implementation, against OpenAI's Chat Completions API (or anything API-compatible
  with it — Azure OpenAI, a local Ollama/LM Studio server, etc., via `planner.openai.base-url`).
  Proves `AiPlannerClient` is a genuine swap point rather than a Copilot-specific claim: it shares
  the exact same prompts as the Copilot implementation (factored out into
  [`PlannerPrompts`](backend/src/main/java/com/refactortool/planner/PlannerPrompts.java) so a
  prompt fix lands for both providers at once) and only differs in how it calls a model. **Not
  yet verified against a live account** — no OpenAI API key was available while writing it —
  unlike the Copilot integration above; test it against a real key before relying on it.

Setup steps for either real provider (CLI/API key setup, which file to edit) are in
[SETUP.md](SETUP.md) rather than duplicated here — including a section on wiring up a different
provider entirely (Gemini, direct Anthropic API, etc.) if neither of these two fits.

### API

- `POST /api/analyze` — body `{ "repoUrl": "..." }` or `{ "repoPath": "..." }` for the app repo,
  plus **optional** `"infraRepoUrl"` / `"infraRepoPath"` for a separate infra repo (Terraform/
  Kubernetes/Helm/Docker/CI config) — not every org keeps infra and app code together. → returns
  `AnalysisResult` JSON (API endpoints, beans, bean dependencies, entities, entity relations,
  jdeps package dependencies, warnings, and `infraSummary` — null if no infra repo was given).
  The infra side is a shallow file inventory/categorization only, not parsed like the Java
  source (see `InfraAnalyzer`) — infra repos span too many unrelated formats to analyze the
  way JavaParser analyzes Java.
- `POST /api/plan` — body `{ "analysis": <AnalysisResult>, "instructions": "..." }` →
  `{ "reportMarkdown": "..." }`. When `infraSummary` is present, both planners surface it
  (the local planner as a short file-count section, the Copilot planner as prompt context it
  can factor into the migration sequence).

### jdeps cross-check is best-effort

`jdeps` needs compiled `.class` files. The analyzer looks for `target/classes` /
`build/classes/java/main`, or tries to run the target repo's own `mvnw`/`gradlew` compile step
(180s timeout) if present. If none of that produces classes, it's skipped with a warning
surfaced in `AnalysisResult.warnings` — the JavaParser-derived bean/entity graph is unaffected.

### Tests

`cd backend && ./mvnw test` covers the JavaParser analyzer against a small fixture Spring
project generated at test time (see `JavaSourceAnalyzerTest`), and the local heuristic
planner's clustering/coupling-signal logic.

### Next phases (from the project brief, not yet built)

- **v1**: preferences panel (injected as system-prompt constraints) + architecture diagram
  upload as a vision attachment; surface diagram-vs-code mismatches in the report.
- **v2**: jQAssistant + Neo4j Graph Data Science (Louvain / label propagation) for an
  algorithmic first-pass clustering instead of the current package-name heuristic; move
  analysis + the AI session to a background job queue; add job status polling to the frontend.
