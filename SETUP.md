# Setup: connecting this to a real AI planner

This repo ships with the AI planner **off** by default (`planner.provider: local` — a
rule-based heuristic, no external calls, nothing to configure). This doc is the checklist for
switching it on against a real GitHub Copilot subscription. Written for someone opening this
repo for the first time. Prefer OpenAI/ChatGPT instead, or a different provider entirely? See
[Using OpenAI or ChatGPT instead](#using-openai-or-chatgpt-instead) and
[Adding a new AI provider](#adding-a-new-ai-provider) further down — the planner is a genuine
swap point, not something wired to Copilot specifically.

## 0. Before you touch anything: data policy check

The Copilot-backed planner sends the full static-analysis graph of whatever repo you point it
at (endpoints, bean/entity names, package structure — not full source) to Copilot. **Before
pointing this at any real company repo**, confirm with your org's Copilot admin what data
retention / model-routing policy applies to your Business/Enterprise Copilot seat. Use the
local planner (the default) for anything you haven't cleared yet — it needs no setup at all.

## 1. Prerequisites

- JDK 21, Node.js LTS, Maven (or the checked-in `backend/mvnw` / `mvnw.cmd` wrapper — no
  separate Maven install needed).
- GitHub Copilot CLI, installed and on `PATH`:
  ```bash
  npm install -g @github/copilot
  ```
- An active GitHub Copilot seat on the account/org you're authenticating with.

## 2. Authenticate the Copilot CLI

Pick one:

- **Interactive (simplest for a first run):**
  ```bash
  copilot
  ```
  then run `/login` inside the prompt and follow the device-code flow. This stores a session
  the SDK will reuse — no token to manage yourself.

- **Token-based (needed for CI or a headless machine):** create a token with Copilot access,
  then set it as an environment variable — **never write it into a file in this repo**:
  ```bash
  export GITHUB_TOKEN=ghp_xxxxxxxxxxxxxxxxxxxx
  ```
  (PowerShell: `$env:GITHUB_TOKEN = "ghp_..."`)

## 3. The one file to edit

Open [`backend/src/main/resources/application.yml`](backend/src/main/resources/application.yml)
and change:

```yaml
planner:
  provider: local   # ← change this to: copilot
```

That's the only required edit. Everything else under `planner.copilot:` in that same file
already has sane defaults (model, timeout) and reads the token from the `GITHUB_TOKEN`
environment variable you set in step 2 — not from the file.

If you'd rather not edit the file (e.g. to keep `local` as the committed default and only run
Copilot mode occasionally), pass it as a flag instead and skip step 3 entirely:

```bash
cd backend
./mvnw spring-boot:run "-Dspring-boot.run.arguments=--planner.provider=copilot --server.port=8081"
```

## 4. Run it

```bash
# Terminal 1 — backend, Copilot-backed planner on :8081
cd backend
./mvnw spring-boot:run "-Dspring-boot.run.arguments=--planner.provider=copilot --server.port=8081"
```

```bash
# Terminal 2 — frontend on :5173
cd frontend
npm install
npm run dev
```

Open `http://localhost:5173`. The UI's **API** field already defaults to
`http://localhost:8081/api`, matching the Copilot-backed port above — no frontend file to edit.
Point **repo path/URL** at any Java/Spring repo, click **Analyze**, then **Generate refactor
plan**.

## 5. If something won't authenticate

The SDK shells out to the separate `copilot` CLI process rather than calling a cloud API
directly — if the planner fails, first confirm `copilot` alone works standalone in a plain
terminal (run a prompt, confirm it responds) before assuming the Java side is broken.

## Using OpenAI or ChatGPT instead

`OpenAiPlannerClient` is a second, real implementation of the same planner interface, using
OpenAI's Chat Completions API. It shares the exact same prompts as the Copilot implementation
(see `PlannerPrompts`) — same report format, same AWS diagram rules — so switching providers
doesn't change what you get back, only which model produces it.

**Honesty note**: this was written and reviewed carefully, but there was no OpenAI API key
available in the environment that built it, so — unlike the Copilot integration — it has not
been verified against a live account. The request/response shape matches OpenAI's published API
docs. Test it once against a real key before relying on it, and open an issue/fix it forward if
something's off.

1. Get an API key from https://platform.openai.com/api-keys.
2. Set it as an environment variable — never write it into a file in this repo:
   ```bash
   export OPENAI_API_KEY=sk-xxxxxxxxxxxxxxxxxxxx
   ```
   (PowerShell: `$env:OPENAI_API_KEY = "sk-..."`)
3. Set the provider, same as the Copilot flow — either edit
   [`backend/src/main/resources/application.yml`](backend/src/main/resources/application.yml)
   (`planner.provider: openai`), or pass it as a flag:
   ```bash
   cd backend
   ./mvnw spring-boot:run "-Dspring-boot.run.arguments=--planner.provider=openai --server.port=8081"
   ```
4. Run the frontend and point the UI's **API** field at whatever port you chose, same as the
   Copilot instructions above.

`planner.openai.model` defaults to `gpt-5.6-sol` (OpenAI's flagship as of 2026-08-27, verified
against OpenAI's own API docs rather than assumed) — change it in `application.yml` (or
`-Dplanner.openai.model=...`) to whatever model your account should use; check OpenAI's current
model list, since names/availability change over time and this default will age.

`planner.openai.base-url` defaults to `https://api.openai.com/v1`, but works with anything that
implements the same `/chat/completions` shape — Azure OpenAI (with its deployment-specific
path), or a local runner like Ollama or LM Studio, without writing new code. If that's the
route you want, this is likely already the simplest way to try a non-cloud model against this
tool.

## Adding a new AI provider

Want Gemini, Claude via the direct Anthropic API, or something else entirely? The planner is
built around one interface — `AiPlannerClient` (two methods: `generateRefactorPlan` and
`generateAwsTerraformPlan`) — and Spring picks whichever implementation matches
`planner.provider` via `@ConditionalOnProperty`. Adding a provider means:

1. Write a class implementing `AiPlannerClient`, annotated
   `@Component` + `@ConditionalOnProperty(name = "planner.provider", havingValue = "yourname")`
   (see `OpenAiPlannerClient` for a small, complete example — plain JDK `HttpClient`, no SDK
   dependency required unless the provider needs one).
2. Reuse the existing prompts from `PlannerPrompts` rather than writing new ones — they're
   provider-agnostic markdown/Mermaid instructions, not Copilot- or OpenAI-specific, and reusing
   them means a prompt fix (like the Mermaid nesting rule already in there) reaches every
   provider at once instead of drifting between copies.
3. Add whatever config properties you need under `planner.yourname.*` in `application.yml`,
   following the same pattern as `planner.copilot.*` / `planner.openai.*` (API key from an env
   var fallback, never a committed default).
4. Set `planner.provider=yourname` to activate it — no changes needed anywhere else (the
   controller, the analysis pipeline, and the frontend all only ever talk to the
   `AiPlannerClient` interface).

## What was cleaned up before this repo went public

This repo previously bundled a third-party sample project (`refactored-bookstore/` — a
hand-done extraction exercise built on SivaLabs' open-source `spring-modular-monolith`) which
carried a checked-in RSA private key used for JWT signing, plus a checked-in test fixture
(`backend/src/test/resources/sample-monolith`). Both are removed entirely — the fixture's
content now lives inline inside `JavaSourceAnalyzerTest` (written to a temp dir at test time)
instead of as persisted files. A root [`.gitignore`](.gitignore) blocks `*.pem`, `*.key`,
`.env*`, and build output (`target/`/`build/`) from ever being committed again. Nothing in this
repo needs a token or password checked in anywhere — the only credential involved is the
`GITHUB_TOKEN` environment variable from step 2, which never touches disk in this project.
