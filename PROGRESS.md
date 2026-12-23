# PROGRESS — SceneMind AI

Target repo: https://github.com/Sai5636789/Makeascene (public; local build —
pushes happen on Sai's approval, same gate as SyncSpace).
Main: `e7250bd` (final delivery verification complete, 2026-11-30 —
see "Final delivery verification" below; Day 4 main was `a4bf121`).
GitHub main was last verified at `5b934409` (Day 1 pushed 2026-11-30
~02:12 EST, issues #1–#5, PRs #6–#7 merged, 0 open issues) — Day 2
and Day 3 have NOT been pushed yet (no push was made in this session;
pushes need Sai's approval). GitHub state was not re-checked in this
session (a direct `git ls-remote` to github.com failed with a TLS
error), so `5b934409` is the last verified GitHub state, not a fresh
one.
Agent work (was branch `feature/agent-orchestrator`, from `ca45bb1`):
merged to main as `8c464d4`; see "Agent orchestrator + genuine MCP
client" below. NOT pushed to GitHub.

## Final delivery verification — merged main `e7250bd` (2026-11-30)

Branch `feature/final-delivery` (local only, no GitHub push, no
issues/PRs). Full suites re-run on merged main, 20-step E2E against the
real stack, real-browser render check, Compose validated by parsing
only. Full report: `docs/DELIVERY.md`.

- **Merged main HEAD:** `e7250bd` (merge: undo/redo, scene export/import,
  PNG + GLB export, editor polish). Prior merges on the path here:
  `99d4040` (final-audit backend fixes: concurrent-run 409, Ollama
  pre-run probe, delete guard), `ddf2d28`/`87d92a3` (templates +
  validated import), `51db1bf` (research harness, reconnect tests,
  render disposal fix, performance observations).
- **Backend suite:** **112 tests, 0 failures, 0 errors, 0 skipped,
  BUILD SUCCESS, ~2m 12s** (`cd backend && ./mvnw test`).
- **Frontend suite:** **160 tests passed, 0 failed, 17 files, ~24s**
  (`npm test -- --watch=false`). **Build:** exit 0, no budget warnings,
  ~17s; initial total 440.83 kB raw / 110.08 kB; editor chunk 786.76 kB
  raw / 163.57 kB (was 736.50 kB — GLB export + undo/redo added code).
- **20-step E2E:** 17 PASS, 3 UNVERIFIED (steps 6/11/13 — Ollama absent
  in this VM), 0 FAIL. Real backend :8080 + frontend dev server :4200 +
  real Postgres/Redis + Chromium. Highlights: MCP 9 tools discovered
  over the real protocol with `get_scene_context` invoked; room → sofa →
  coffee table → TV built progressively to VALID; manual transform via
  the properties panel persisted (sofa Z −1.5 → 0.5, rev 6); deliberate
  collision INVALID (0.850 m) with suggestion → deterministic move →
  VALID; UI Save rev 8 → 9; refresh + backend restart both preserve the
  scene byte-identically (rev 13, 9 objects, VALID, 14 version rows);
  other-user GET/PATCH → 404, unauthenticated GET → 403. Extras all
  PASS: templates (3/3 open, rev 0, VALID), undo/redo round-trip
  (delete 10 → 9, undo → 10, redo → 9), valid import 200 (rev +1) +
  invalid import 400 with revision unchanged, PNG 76,999 bytes, GLB
  171,900 bytes (`glTF` magic), two-tab live sync (Plant A, no refresh),
  dashboard lists the project. Scratch project deleted afterwards (204);
  demo + templates untouched (all rev 0).
- **Render check:** editor, dashboard, agent panel (Ollama-down state),
  validation tab, export menu — all render; **0 console errors, 0 page
  errors, 0 failed requests**. Screenshots `work/screenshots/43`–`54`.
  Framing note (not a regression — same as Day 2 shot 18): the default /
  reset camera sits outside the room walls, so furniture is hidden until
  Hide walls / orbit / focus; Hide walls (54) shows the furnished room
  rendering correctly. Focus (F) zooms very close (camera inside the
  sofa's bounding volume, shot 53).
- **Docker/startup:** `infrastructure/docker-compose.yml` parsed
  (4 services, healthchecks, named volumes `postgres-data`/`redis-data`,
  Postgres/Redis loopback-only, `AGENT_MCP_BASE_URL=http://backend:8080`)
  and `docker compose config` passes. **Finding + fix:** the Compose
  file referenced a `frontend/Dockerfile` that did not exist anywhere in
  the repo — `docker compose up --build` would have failed on the
  frontend service. Added `frontend/Dockerfile` (multi-stage Node 22 →
  nginx, `/api` proxied to `backend:8080`) + `frontend/nginx.conf`;
  the fix itself is **unverified** (Docker blocked in this VM) until the
  Mac build runs. `.env.example` checked: dev placeholders only, no real
  credentials. `docker compose up` itself NOT run here — live Mac run
  remains.
- **Docs updated on this branch:** README rewritten for the final state
  (Mermaid diagrams, demo sequence, verified-results table);
  `docs/architecture.md` (9 tools, 14 events, templates/import/
  undo-redo/export, guards, probe, frontend Dockerfile);
  `docs/mcp-tools.md` (suite count 112, transcript note);
  `docs/scene-schema.md` (positive scale, export/import = this document);
  `docs/websocket-events.md` (VERSION_RESTORED payload fixed, verified
  note); `docs/research-evaluation.md` (live still PENDING, probe note);
  `docs/api-contracts.md` (undo/redo UI wired, export menu);
  new `docs/DELIVERY.md` (the final delivery report).
- **Known limitations (unchanged from the audit, still open):** all 5
  verification prompts UNVERIFIED (no live model); A-vs-B `live`
  PENDING; multi-instance fan-out unverified; single-instance guards
  only; pre-run probe gap; gizmo Y-drift; `save_scene` description not
  persisted (by design); MCP GET `/mcp` stream 403 noise; no render-load
  stress beyond ~10 objects.
- **What remains on Sai's Mac:** `docker compose up --build` with
  Ollama up (first check that the frontend Dockerfile builds); health
  `ollama: UP`; the 5 verification prompts from the agent panel; the
  A-vs-B live harness run; then decide on the model (`qwen2.5:7b` is
  provisional). GitHub push of Days 2–5 is still pending Sai's approval
  (last verified GitHub main `5b934409`, Day 1 only).

## Scene templates + validated import (branch `feature/scene-templates-export`, verified 2026-11-30)

Backend-only; local only, no GitHub push, no issues/PRs. Full suite:
**107 tests, 0 failures** (86 at Day 4 + 21 new).

### Scene templates

- **Factory** (`scenes/SceneTemplates.java`): builds the three template
  documents (schema v1, revision 0) ONLY from the real 15-asset catalog
  plus a room shell (Floor + four walls) in the exact `createRoom`
  convention — no invented assets; object dimensions and floor-rest
  heights (height / 2) come from `CatalogAssetService`.
  - **Modern Living Room** — 6×5×2.7 m; TV against the north wall,
    coffee table between it and the sofa, a plant in each far corner,
    warm lighting (ambient `#ffd9a0` at 0.9, directional `#fff2dd`).
    10 objects (5 room + 5 furniture).
  - **Professional Office** — 8×6×2.7 m; four desks in a row with one
    chair behind each, bookshelf against the south wall. 14 objects.
  - **Minimalist Bedroom** — 5×4×2.7 m; double bed, cabinet against
    the east wall, floor lamp and plant in the south corners. 9 objects.
- **Seeding** (`configuration/TemplateSeeder.java`, `@Order(2)` after
  `DemoSeeder`'s `@Order(1)`, skipped under the `test` profile):
  idempotent — creates a "Templates" project for the demo user holding
  the three template scenes at revision 0, skipping any scene that
  already exists by name (edits are never overwritten). Each document
  is validated against the JSON schema AND the spatial validator before
  it is written; a failing template fails startup loudly. No Flyway
  migration was needed (no schema change).
- **`GET /api/v1/templates`** (`scenes/TemplateController.java` +
  `TemplateService`): read-only list in definition order —
  `{id (stable slug), name, description, sceneId, projectId}`.
  Authenticated but not owner-scoped (shared read-only data, like the
  asset catalog); `[]` when nothing is seeded. Template scenes are
  ordinary scenes: they open via `GET /api/v1/scenes/{sceneId}` and
  edit/persist with normal revisions. Caveat: opening/editing goes
  through the normal owner-scoped scene endpoints, so it works as the
  demo user; another user opening a template `sceneId` reads 404.
- **Tests:** `SceneTemplatesTest` (7 — each template builds and
  validates VALID, per-template contents, catalog-only assets with
  exact catalog dimensions, unknown slug rejected) and
  `TemplateApiTest` (4 — lists 3 in order with slugs/sceneIds, every
  listed scene opens as a normal scene, empty when unseeded,
  unauthenticated 403, another user's "Templates" project is not the
  demo user's). Note: `TemplateApiTest` uses `templates-demo@test.local`
  as the demo address via `@TestPropertySource` — the real
  `demo@scenemind.local` already exists in the shared test database
  (seeded by the live backend), so registering it 409s.

### Validated scene import

- **`POST /api/v1/scenes/{sceneId}/import`** (+ project-scoped mirror
  `POST /api/v1/projects/{projectId}/scenes/{sceneId}/import`),
  `SceneDomainService.importDocument` + `SceneObjectController`:
  the body is a complete scene document (same schema as an export).
  Validated twice before anything is written — JSON schema first, then
  spatial — either failure rejects with **400** naming the failed
  check: `"Scene import failed schema validation: …"` or `"Scene
  import failed spatial validation: COLLISION: …"`. Spatial `WARNING`
  (only partial-support warnings) is accepted; only `INVALID` is
  rejected. On success the document replaces the scene as a normal
  revision bump + `scene_versions` row, broadcasting `SCENE_UPDATED` +
  `SCENE_SAVED`, exactly like a full-document save.
- **`expectedRevision` is a required query parameter**
  (`?expectedRevision={n}`) — NOT in the body, because the body IS the
  scene document and the schema forbids extra fields. Missing → 400
  `"expectedRevision is required (?expectedRevision=)"`; stale → 409
  `STALE_REVISION`; active agent run → 409 `ACTIVE_AGENT_RUN`;
  cross-owner → 404; unknown scene → 404.
- **The document's own `sceneId`, `name` and `revision` are ignored**
  and forced to the target scene, so an export of scene A imports
  cleanly into scene B (they must still be present and schema-valid).
- Full contract with examples: `docs/api-contracts.md` ("Scene
  templates" + "Validated scene import") — exact and final for the
  frontend import UI. `README.md` API list updated.
- **Tests:** `SceneImportApiTest` (10 — export → import rev 0→1,
  re-import of the export rev 1→2 with matching content, 3 version
  rows; cross-scene import normalizes sceneId/name; bad schema 400,
  collision 400, unknown asset 400, missing expectedRevision 400,
  stale 409, cross-owner 404, unknown scene 404, project-scoped
  mirror).

### Live verification (running backend from this branch, 2026-11-30)

Demo login → scratch project (deleted afterwards, 204; scene then
404) + the seeded templates, untouched at revision 0 throughout.

- Startup log: `Seeding Templates project for demo@scenemind.local`
  → all three scenes seeded (10 / 14 / 9 objects, revision 0).
  **Restart check:** second start logged `already present, skipping`
  for all three and `GET /api/v1/templates` still returned exactly 3
  with identical scene/project ids — seeder is idempotent.
- `GET /api/v1/templates` → 3 entries in definition order
  (`modern-living-room`, `professional-office`, `minimalist-bedroom`).
- Each template `GET`s correctly (revision 0) and validates **VALID**
  over `POST .../validate` (0 issues): living room 10 objects, office
  14, bedroom 9.
- Import happy path: living-room export imported into the scratch
  scene rev 0→1 (10 objects, content matches), export re-imported
  rev 1→2, 3 `scene_versions` rows.
- Invalid imports: schema-invalid doc (lighting removed) → **400**
  `"Scene import failed schema validation: $: required property
  'lighting' not found"`; two sofas at the same spot → **400**
  `"Scene import failed spatial validation: COLLISION: Objects 'Sofa'
  and 'Sofa Two' intersect by 0.850 m."` Revision stayed 2 after both
  rejections (nothing written).
- Known issue: none. The seeded Templates project/scenes now exist in
  the shared dev database (seed data, idempotent — a merge to main
  keeps them; deleting them would just re-seed on next start).

## Agent orchestrator + genuine MCP client (verified 2026-11-30)

Backend-only; no GitHub push, no issues/PRs. Full suite at the time:
**68 tests, 0 failures** (58 baseline + 10 new) — now 69 with the
Day 3 collision-correction test (see "Day 3").

- **Config** (`scenemind.agent`, all env-overridable): max-tool-calls 25,
  max-iterations 25, run-timeout 300s, mcp-base-url (default
  `http://[::1]:8080` — the backend's own `/mcp`), max-validation-rounds
  3. Ollama settings stay under `spring.ai.ollama` (model `qwen2.5:7b`,
  temperature 0.2).
- **Persistence (Flyway V3):** `agent_runs` gains summary, error,
  started/finished at, duration_ms, tool_call_count; `agent_tool_calls`
  gains status (`OK`/`ERROR`), duration_ms, error. Entities `AgentRun`
  (+ `AgentRunStatus`: QUEUED, RUNNING, VALIDATING, COMPLETED, FAILED,
  CANCELLED, PARTIALLY_COMPLETED) and `AgentToolCall` + repositories.
- **Genuine MCP client** (`agent/McpAgentClient.java`): a real
  `McpSyncClient` over Streamable HTTP to the backend's own `/mcp`,
  authenticated with the calling user's JWT as Bearer — one client per
  run, closed when the run ends. Discovers the live tools
  (`tools/list`) and executes only through `client.callTool`; the agent
  NEVER calls `SceneDomainService` / `SceneMcpTools` directly. Tool
  results are parsed as text JSON; `isError` results and transport
  failures/timeouts come back as structured outcomes, never exceptions.
  Verified over the real protocol (`McpAgentClientTest`): discover 9
  tools, context → search → add → validate → save, persisted scene
  confirmed via REST GET; stale revision is a structured outcome.
- **Orchestrator** (`agent/AgentRunService.java`, async on a dedicated
  bounded daemon pool `agentRunExecutor`, 2 core / 4 max): mark RUNNING
  → discover tools → loop the model (one structured decision per turn:
  `CALL_TOOL` or `DONE`) → validate each decision against the
  *discovered* schemas (unknown tool, missing required arg, wrong type,
  unknown property → recorded failed attempt, never executed) →
  execute via the MCP client, one persisted `AgentToolCall` row per
  attempt. Repeated identical failed calls are aborted before execution
  with a warning. `STALE_REVISION` triggers an automatic
  `get_scene_context` re-read. On `DONE` the orchestrator calls
  `validate_layout` itself (status `VALIDATING`); VALID → COMPLETED,
  issues → up to 3 correction rounds, issues remaining →
  `PARTIALLY_COMPLETED` with the issues listed. Budgets
  (max-tool-calls / max-iterations / run timeout) end the run as
  `PARTIALLY_COMPLETED` / `FAILED` with a clear summary. Cancellation
  is cooperative (flag + immediate `CANCELLED` row; 409 once terminal)
  and per-run locks keep a cancel from being overwritten by a stale
  save. No chain-of-thought is persisted; no secrets/tokens are logged
  or stored.
- **Model seam** (`agent/AgentLlmClient.java`): the model returns one
  structured decision per turn, so tests inject a stub (no Ollama
  calls). The production `OllamaAgentLlmClient` renders the discovered
  tool schemas into the prompt and parses the JSON-envelope fallback
  (`{"action":"CALL_TOOL",…}` / `{"action":"DONE",…}`); a reply with no
  JSON envelope is treated as a prose `DONE` summary. Native Spring AI
  tool calling is deliberately not used: the envelope keeps every
  decision inspectable before execution. Ollama unreachable → the run
  ends `FAILED` with an error starting "Ollama is unavailable" (same
  wording family as the chat 503); `POST /api/v1/agent/chat` keeps its
  existing fail-soft 503.
- **System prompt** (`AgentRunService.SYSTEM_PROMPT`, exact rules in
  `docs/agent-runs.md`): inspect first with `get_scene_context`;
  meters/radians; only real asset IDs from `search_assets`; always the
  current revision as `expectedRevision`; respect room bounds; never
  remove unrelated objects; validate and correct collisions; never
  claim success when a tool failed; explain what the tools cannot do;
  end with a concise summary.
- **REST APIs** (`agent/AgentRunController.java`, all owner-scoped via
  the scene's project, cross-owner → 404): `POST
  /api/v1/scenes/{sceneId}/agent-runs` → 202 `QUEUED`;
  `GET /api/v1/agent-runs/{runId}`; `POST
  /api/v1/agent-runs/{runId}/cancel` → 200 `CANCELLED`, 409 if terminal;
  `GET /api/v1/agent-runs/{runId}/tools` (arguments/result as JSON
  objects); `GET /api/v1/scenes/{sceneId}/agent-runs` (list).
- **Ninth MCP tool `update_lighting`** (`mcp/SceneMcpTools.java`):
  wraps `SceneDomainService.updateLighting` (ambient/directional merge
  + schema re-validation) with the same revision guard and structured
  errors; e.g. warm lighting is ambient `#ffd9a0` at 0.9 with
  directional `#fff2dd`. Tool discovery, REST listing and verification
  tests now expect 9 tools; `docs/mcp-tools.md` §9 documents it.
- **Tests:** `AgentRunApiTest` (5: Ollama down → 202 → `FAILED` with
  the clear error, rows persisted, no tool calls; cross-owner 404;
  cancel-on-terminal 409; blank prompt 400; scene run list),
  `AgentRunOrchestratorTest` (3, stubbed LLM, real MCP: stops at
  max-tool-calls=3; invalid args + unknown tool recorded, not executed,
  scene untouched at revision 0; cancel of a `RUNNING` run keeps the
  tool calls made so far), `McpAgentClientTest` (1),
  `McpServerToolsTest.updateLightingHappyPathAndErrors` (1).
  Full docs: `docs/agent-runs.md`.
- **Bugs found and fixed during agent verification:**
  1. **Run deleted mid-run → FK violation:** deleting a project while
     a run was executing made the run thread's next tool-call insert
     fail on `agent_tool_calls_agent_run_id_fkey` (logged as an ERROR).
     The orchestrator now aborts quietly when its run row disappears
     (`RunGoneException`, loop-top `existsById` check).
  2. **Cancel test left Tomcat's graceful shutdown waiting 30s:** the
     run thread's MCP client session (GET `/mcp` stream) was still open
     when the test tore the project down, so shutdown waited out its
     30s grace period (`Surefire is going to kill self fork JVM`). The
     cancel test now lets the run thread finish its post-cancel
     validation and close its MCP client before deleting the project;
     the wait is gone. The agent executor's threads are daemon, so
     background runs can never keep the JVM alive after shutdown.
  3. **Pre-existing, not fixed:** the MCP client's long-lived GET
     `/mcp` stream requests are denied by Spring Security
     (`AuthorizationDeniedException`, "response is already committed")
     even though POSTs with the same request customizer succeed — 32
     occurrences in one `McpVerificationClientTest` run, which predates
     the agent work. Tools work; the noise is unchanged.

## AI agent panel (frontend — built against the agent-run API contract, 2026-11-30)

Branch `feature/agent-panel` (local only, not pushed to GitHub), merged
to main as `c391085`. The backend agent-run endpoints were being built
in parallel, so the panel was coded against the fixed contract; it has
since been exercised against the live backend — see "Day 3" below.

- **Agent service** (`frontend/src/app/core/services/agent.service.ts`):
  `startRun` (POST `/api/v1/scenes/:sceneId/agent-runs` → 202 QUEUED),
  `getRun`, `cancelRun` (409 when already terminal), `getRunTools`.
  JWT via the shared auth interceptor, like every other `/api` call;
  only a network failure (status 0) marks the backend unreachable.
  Helpers: `isAgentRunTerminal` (COMPLETED / FAILED / CANCELLED /
  PARTIALLY_COMPLETED), `isOllamaUnavailableError`, `formatDurationMs`
  ("850 ms" / "12.4 s" / "1m 23s").
- **Agent panel** (replaces the disabled placeholder in
  `ai-agent-panel.component.ts`; embedded unchanged in the editor's AI
  Agent tab): prompt textarea + Send, the 5 verification prompts as
  clickable chips, status badge with spinner while active
  (QUEUED / RUNNING / VALIDATING / COMPLETED / FAILED / CANCELLED /
  PARTIALLY_COMPLETED), tool-call count and duration, final summary,
  expandable tool-call records (tool name, OK/ERROR, duration,
  arguments + result as JSON, error text), Cancel while active, Send
  disabled while a run is active or the prompt is empty. Polls GET run
  + GET tools every ~2 s while active and stops at a terminal status.
  On a terminal state the authoritative scene is reloaded once via
  `SceneSyncService.reloadScene()` (guarded per run id, never twice),
  so the viewport shows what the agent built.
- **Honest degraded state:** with Ollama down the run is shown going
  QUEUED → RUNNING → FAILED with the backend's "Ollama is unavailable"
  error verbatim, plus the plain explanation ("Ollama isn't running on
  this machine — start it with `ollama serve` and pull `qwen2.5:7b`,
  then retry"). No fabricated statuses, no fake tool records.
- **Tests:** `agent.service.spec.ts` (8: start → QUEUED, poll
  transitions to COMPLETED, tool list, cancel, cancel 409, FAILED with
  the Ollama error verbatim, unreachable-marked only on status 0,
  duration formatting) and `ai-agent-panel.component.spec.ts` (8:
  five chips, chip fills prompt, send shows QUEUED + disables Send,
  RUNNING → COMPLETED with summary + one scene reload, tool-record
  expansion, Ollama-unavailable error shown honestly, cancel →
  CANCELLED + one reload, empty prompt not sent). Frontend suite:
  **95 passed, 0 failed (13 files)** — was 79 / 11. Production build
  initially warned that this component exceeded the 4.00 kB
  component-style budget by 103 bytes; fixed during Day 3 verification
  by trimming six cosmetic declarations (see "Day 3" below) — build now
  passes with no budget warnings.
- **Verified live on Day 3:** real-browser render + Ollama-down run
  against the running backend — see "Day 3" below. The panel section's
  earlier "not yet verified" note is superseded by that section.

## Day 3 — Agentic AI + MCP integration (verified 2026-11-30)

Merged main `c391085` (merges `8c464d4` agent orchestrator + genuine
MCP client, `c391085` AI agent panel). All verification below ran on
that exact main — backend tests, live backend, and real browser.

### Verification finding: the running backend was stale — restarted

The backend found listening on :8080 when verification started had
been started 07:24–07:25 UTC, before `update_lighting` (07:57) and the
agent-run API (08:00) were even committed: `GET /api/v1/mcp/tools`
listed only 8 tools and `POST .../agent-runs` returned 500 "No static
resource". That backend was killed (its scratch project deleted first,
HTTP 204) and a fresh backend started from main `c391085` (Tomcat up
08:41:20 UTC, "Started SceneMindApplication in 21.16 seconds", demo
seed already present). Every live result below is against the fresh
backend; the stale-backend numbers are not quoted anywhere as Day 3
results.

### MCP client, real protocol (10 tests, 0 failures, 1:17)

`McpAgentClientTest` (1) + `McpVerificationClientTest` (1) +
`AgentRunOrchestratorTest` (3) + `AgentRunApiTest` (5) —
**Tests run: 10, Failures: 0, Errors: 0, Skipped: 0. BUILD SUCCESS.**

- `McpAgentClientTest`: agent client discovers exactly the 9 tools
  (`add_object, create_room, get_scene_context, remove_object,
  save_scene, search_assets, update_lighting, update_object,
  validate_layout`); context → search sofa (≥1 match) → add sofa →
  validate VALID → save → revision 2; stale revision comes back as a
  structured `STALE_REVISION` outcome, not an exception; REST GET
  confirms rev 2 with 1 sofa object.
- `McpVerificationClientTest` live transcript (random port, JWT auth):
  `[1] connect: POST http://[::1]:40553/mcp (Streamable HTTP, JWT
  auth)` → server `scenemind-mcp-server 0.1.0`; `[2] discover tools:
  [add_object, create_room, get_scene_context, remove_object,
  save_scene, search_assets, update_lighting, update_object,
  validate_layout]`; `[3] get_scene_context: revision=0 objects=0`;
  `[4] create_room: revision=1 objectIds=5`; `[5] search_assets
  'sofa': totalMatches=1`; `[6] add_object:
  objectId=ac730969-feaa-423e-a823-e737bc474b7c revision=2`; `[7]
  update_object: revision=3 position=[1.0,0.425,-1.0]`; `[8]
  validate_layout: status=VALID`; `[9] save_scene:
  checkpointId=cdf86d8d-46cf-494b-a49c-e7ab9e58c589 revision=4`; `[10]
  GET /api/v1/scenes/918fdf00-...: revision=4 objects=6` — persisted
  result confirmed: room + sofa at `[1.0, 0.425, -1.0]`, revision 4.
- `AgentRunOrchestratorTest` (3, stubbed LLM, real MCP): stops at
  max-tool-calls=3; invalid args + unknown tool recorded, not
  executed, scene untouched at revision 0; cancel of a `RUNNING` run
  keeps the tool calls made so far.
- `AgentRunApiTest` (5): Ollama down → 202 → `FAILED` with the clear
  error, rows persisted, no tool calls; cross-owner 404;
  cancel-on-terminal 409; blank prompt 400; scene run list.
- Known pre-existing noise, unchanged: the MCP client's long-lived GET
  `/mcp` stream requests are denied by Spring Security
  (`AuthorizationDeniedException`, "response is already committed") —
  POSTs with the same customizer succeed; tools work.

### Live agent-run end-to-end, Ollama down (running backend, not MockMvc)

Demo login → scratch project `db69f789-...` + scene `e660d281-...`
(both deleted afterwards, HTTP 204) → `POST
/api/v1/scenes/{id}/agent-runs` with prompt "Add a sofa to the room
and validate the layout." → **202 QUEUED**, run
`927348af-ad57-4330-8861-c89612c2e594` → poll: **QUEUED → RUNNING →
FAILED** in ~2.8 s wall time.

- Final run row: `status=FAILED`, `toolCallCount=0`,
  `durationMs=1128`, `startedAt 2026-11-30T08:41:36.748200Z`,
  `finishedAt 2026-11-30T08:41:37.876754Z`.
- Error (verbatim, starts "Ollama is unavailable"): "Ollama is
  unavailable (model qwen2.5:7b, base URL from OLLAMA_BASE_URL).
  Install Ollama on the host and pull the model; see README. Cause:
  Invalid status line: \"muse: Other TCP connections is turned off
  for this assistant. ...\"" (the cause text is this VM's network
  sandbox refusing the localhost:11434 TCP connection; Ollama itself
  is absent — no binary, nothing listening on :11434).
- `GET .../agent-runs/{id}/tools` → `[]` (0 tool calls).
- `psql` confirmed before cleanup: `agent_runs` has the FAILED row
  (0 tool calls, 1128 ms); `agent_tool_calls` has 0 rows for the run.
  After the scratch project was deleted the run row cascaded away
  (count 0) — cascade delete works.
- `GET /api/v1/mcp/tools` on the live backend lists all **9** tools
  including `update_lighting`.

### Collision-correction scenario through the MCP client (no model)

New regression test `mcp/CollisionCorrectionTest.java` (real MCP
client over Streamable HTTP, `McpTestSupport` pattern) — **1 test,
0 failures**. Transcript:

```
[collision] room created, revision 1
[collision] Sofa One at [0.0, 0.425, 0.0], Sofa Two at [0.0, 0.425, 0.0], revision 3
[collision] validate -> INVALID, issue: Objects 'Sofa One' and 'Sofa Two' intersect by 0.850 m.
[collision] suggestion for Sofa Two: [-1.75, 0.425, -1.8] (Free position for 'Sofa Two' without collision.)
[collision] Sofa Two moved to [-1.75, 0.425, -1.8], revision 4
[collision] revalidate -> VALID
```

REST GET confirms rev 4, 7 objects (floor + 4 walls + 2 sofas), Sofa
Two at the suggested position. The suggestion path worked first
time — no bug found, no fix needed. This is the exact suggest → move
→ revalidate round-trip the orchestrator's correction loop relies on.

### Real-browser render check (Playwright + cached Chromium)

Playwright-core 1.55.0 driving the cached Chromium 1255 headless
(`--use-gl=swiftshader`), frontend dev server :4200 (already running,
serves current source), fresh backend :8080. Demo login → editor on
Studio Scene → AI Agent tab. Screenshots read directly:

- `work/screenshots/28-agent-panel.png` — editor renders: hierarchy
  with the 7 demo objects, asset library with thumbnails, 3D viewport
  (table, chairs, column, sphere, cone), AI Agent tab open with the
  prompt input, all **5 suggestion chips**, the first chip's prompt
  filled into the textarea, **Send enabled** (blue), "No agent run
  yet. Send a prompt to start one." Status bar: Backend: connected,
  Revision: 0, Objects: 7, Rendering: renderer OK, All changes saved.
- Submitted the first chip's prompt from the panel. Sampled badge:
  **QUEUED → FAILED** (RUNNING was not sampled — the run failed in
  592 ms while the panel polls every 2 s; the REST live run above
  shows the full QUEUED → RUNNING → FAILED path).
- `work/screenshots/29-agent-panel-ollama-down.png` — panel in the
  failed state: **FAILED** badge, "0 tool calls · 592 ms", the prompt
  quoted, the backend's "Ollama is unavailable (model qwen2.5:7b,
  base URL from OLLAMA_BASE_URL)…" error verbatim, plus the plain
  explanation "Ollama isn't running on this machine — start it with
  `ollama serve` and pull `qwen2.5:7b`, then retry." No fabricated
  statuses, no fake tool records.
- **Console errors: 0. Page errors: 0. Failed requests: 0.** Console
  warnings (5): the known `THREE.WebGLShadowMap:
  PCFSoftShadowMap has been removed` deprecation notice, plus 4
  SwiftShader `GPU stall due to ReadPixels` performance warnings
  (headless software-GL noise, not app errors).
- No regression from Day 2: after the failed run the canvas still
  renders, Studio Scene still shows its 7 objects; REST GET confirms
  Studio Scene untouched at **revision 0, 7 objects**. The run is
  recorded on the scene: 1 run, FAILED, 0 tool calls.
- (Script note: the first two Playwright attempts failed on script
  bugs, not app bugs — the tabs use `role="tab"`, not `button`, and
  the `.chip` selector also matches the asset-library category chips,
  so the agent chips must be scoped to `app-ai-agent-panel`.)

### The 5 verification prompts — all UNVERIFIED (no live Ollama model)

Ollama is absent in this VM (no binary, nothing on :11434); no model
was installed and none was attempted. None of the 5 prompts below has
been run against a live model — each is **UNVERIFIED**, not passed:

1. Create a 6×5 m living room with a sofa, coffee table, TV, two
   plants and warm lighting — UNVERIFIED (no Ollama model in this VM).
2. Create an office with 4 desks, 4 chairs and a bookshelf —
   UNVERIFIED (no Ollama model in this VM).
3. Move the sofa closer to the TV and make it dark blue —
   UNVERIFIED (no Ollama model in this VM).
4. Find the overlapping furniture and correct the layout —
   UNVERIFIED (no Ollama model in this VM).
5. Add two floor lamps near the sofa — UNVERIFIED (no Ollama model in
   this VM).

To verify on Sai's Mac: `ollama serve`, `ollama pull qwen2.5:7b`,
health should show `ollama: UP`, then run each prompt from the AI
Agent panel and check the scene it builds, the tool calls it makes,
and the final validation status. The collision-correction *mechanism*
(prompt 4's machinery) is verified without a model via the
`CollisionCorrectionTest` above; the model's *use* of it is not.

### Component-style budget fix (trivial CSS trim, committed on main)

`npm run build` warned `ai-agent-panel.component.ts` exceeded the
4.00 kB component-style budget by 103 bytes. Fixed without raising
the budget by trimming six cosmetic declarations: `line-height` and
`text-align` from `.chip`, `letter-spacing` from `.prompt-label`,
`.badge` and `.section`, `flex-shrink` from `.spinner`, and
`white-space` from `.tool-duration` (~137 bytes minified). Build now
passes with **no budget warnings**; frontend tests still 95/95 (see
Tests table).

## Day 4 — Real-time WebSockets, security, scene editing (verified 2026-11-30)

Merged main `b9b8377` (merges `51257e3` realtime events + Redis,
`54acc5f` checkpoints/guard/auth/Compose, `08abb49` realtime frontend,
plus merge-resolution commit `b9b8377`). Local only — nothing pushed
to GitHub. Backend **86/86 tests**, frontend **133/133 tests** (14
files), both re-run on merged main (see Tests table).

### Real-time events over STOMP (no simulated progress)

- **Envelope** (`realtime/SceneEvent`, `SceneEventType`): `{eventId,
  eventType, projectId, sceneId, runId, objectId, revision, timestamp
  ISO-8601, payload}`; exactly the 14 types: AGENT_STARTED,
  AGENT_COMPLETED, AGENT_FAILED, AGENT_CANCELLED, TOOL_STARTED,
  TOOL_COMPLETED, TOOL_FAILED, OBJECT_ADDED, OBJECT_UPDATED,
  OBJECT_REMOVED, SCENE_UPDATED, VALIDATION_COMPLETED, SCENE_SAVED,
  VERSION_RESTORED. Topics: `/topic/projects/{id}/scene-events`,
  `/agent-events`, `/validation-events`, plus `/user/queue/errors`.
  Full contract: `docs/websocket-events.md`.
- **Emission points:** `SceneDomainService` publishes OBJECT_* on
  object add/patch/delete, SCENE_UPDATED on full save/lighting/room,
  SCENE_SAVED on save/checkpoint, VERSION_RESTORED on restore;
  `SceneObjectController` publishes VALIDATION_COMPLETED on REST
  validate; `AgentRunService` publishes AGENT_STARTED, terminal
  AGENT_COMPLETED/FAILED/CANCELLED, and TOOL_STARTED/COMPLETED/FAILED
  around every persisted tool-call attempt (unknown tool, invalid
  args, repeated call, real outcome, STALE_REVISION re-read,
  validate_layout rounds). PARTIALLY_COMPLETED maps to
  AGENT_COMPLETED with the true status in the payload (no 15th type).
  Tool events bracket real persisted `agent_tool_calls` rows; agent
  events follow real run-row transitions.
- **After-commit guarantee:** `SceneEventPublisher` defers via
  `TransactionSynchronizationManager.afterCommit` inside a
  transaction, delivers immediately outside one (async agent thread).
  A rolled-back mutation (409/400) never emits — proven by test.
- **Redis Pub/Sub (committed events only):** delivery is Redis-only —
  publisher → `scenemind:events:{projectId}` → listener → STOMP, so
  the round-trip is real, not bypassed. Dedup is **per instance**
  (`scenemind:events:seen:{instanceId}:{eventId}`, SET NX, 10-min
  TTL): the first version used a global seen-set and the full suite
  caught the flaw — stale Spring test contexts' listeners claimed
  eventIds and starved the live context. A global set would likewise
  break multi-instance fan-out, so each instance forwards once to its
  own clients. A Redis outage is logged, never fails an
  already-committed mutation. PostgreSQL stays the source of truth.
  **Multi-instance fan-out is unverified** (Compose can't run here);
  the channel + per-instance dedup design supports it, but no
  two-instance run has happened.
- **Subscription authorization:** SUBSCRIBE to
  `/topic/projects/{id}/…` is allowed only if the authenticated user
  owns the project (`ProjectService.getOwned`). Rejected subscriptions
  are dropped (never registered) and a
  `{"code":"FORBIDDEN","message":…,"destination":…}` error is sent to
  `/user/queue/errors`. Non-project `/topic/…` destinations are
  rejected the same way. Unauthenticated CONNECT stays rejected.

### Angular STOMP client + incremental viewport

- **RealtimeService** (`@stomp/stompjs` 7.5.0): JWT in the CONNECT
  header (refreshed on reconnect), library exponential-backoff
  reconnect (1 s initial, doubling, capped 30 s), 10 s heartbeats,
  per-project subscribe/unsubscribe, cleanup on destroy. Dedupe by
  `eventId` (last 1000). Revision discipline: missing/stale/out-of-order
  revision or VERSION_RESTORED → full `reloadScene()`; revision ==
  local+1 → incremental apply only (`OBJECT_ADDED/UPDATED` →
  `applyRemoteObject()` + revision, `OBJECT_REMOVED` →
  `removeRemoteObject()`), never a whole-scene rebuild per event;
  `SCENE_SAVED/SCENE_UPDATED` adopt the revision. Pre-load events
  reconcile in `afterSceneLoaded()`.
- **Viewport:** `syncScene()` keeps a per-object JSON-signature map
  and only calls `RenderingService.updateObject()` for objects whose
  document actually changed.
- **Agent panel live + polling fallback:** subscribes to
  `agentEvents$`. The ~2 s REST poll tick is skipped while the socket
  is connected AND has delivered an event for this run within the last
  10 s; otherwise it polls. A terminal WS event is confirmed with one
  REST `forkJoin(getRun + getRunTools)` before `onTerminal()`. Panel
  shows "live updates" vs "polling for updates" and a "Running:
  \<tool\>" line. Lock state is fed by WS events and panel REST notes.
- **Toast fix (Day 3 nit, fixed):** "Scene updated by the agent."
  now toasts ONLY for COMPLETED / PARTIALLY_COMPLETED; FAILED/CANCELLED
  reload silently (verified live — no toast on the FAILED run).

### Manual editing completeness

- All gaps were frontend-only — **no missing backend endpoints**.
  Property edits (rename/visibility/color/numeric transforms/
  dimensions/material sliders) persist immediately via PATCH
  (color/sliders preview locally on `input`, persist on `change`);
  Delete does a server DELETE; duplication added (`duplicateObject()`:
  new UUID, "\<name\> copy", +0.5 m X). Camera focus, Save, selection
  sync already existed.
- **Mutation serialization (race bug found by the render check,
  fixed):** a numeric position edit followed by Duplicate produced
  "Could not save the move. The server returned an error (500)" with
  `duplicate key value violates unique constraint
  "scene_versions_scene_id_revision_key"`. Root cause: the properties
  panel's `(change)` fires once from the edit and again natively on
  blur, and the blur-change PATCH raced the Duplicate POST — both
  carried the same `expectedRevision`. Fix, frontend-only:
  `SceneSyncService` runs all mutations through a **serial promise
  queue** (each reads the current revision only when it starts; the
  editor's full-document Save goes through the same queue), and the
  properties panel **skips a persist when the value is unchanged**.
- **Backend atomicity gap (found at merge, fixed):** the same race
  could still 500 from two tabs, or agent + user concurrently — the
  stale check and the version-row insert were not atomic. `persist()`
  now flushes the version row inside the transaction and translates a
  duplicate-key collision into a clean 409 `STALE_REVISION` (the
  winning transaction already holds the next revision, so that is the
  current revision). Regression test
  `concurrentMutationsWithSameRevisionLoseWith409Not500`: two threads
  racing the same expectedRevision get exactly one success and one
  stale-revision 409.
- **Active-run lock (UI side):** while a run is QUEUED/RUNNING/
  VALIDATING the editor shows an amber banner, disables
  transform-mode buttons, detaches the gizmo, disables hierarchy
  hide/delete, asset cards, room create/replace, validation "Move to
  suggested position", and properties inputs. Camera focus/orbit and
  Save stay enabled. Non-stale 409s surface the server's message
  without reloading (stale 409s still reload + toast).

### Checkpoints, active-run guard, auth hardening

- **Checkpoints:** manual save verified to write a `scene_versions`
  row (create → 1 row, PUT save → 2 rows). `AgentRunService` writes a
  **pre-run checkpoint** before the model is consulted (fails the run
  before any tool call if the checkpoint fails) and a **post-run
  checkpoint on COMPLETED only** (best-effort — a failure is logged,
  never overturns COMPLETED). No post-run checkpoint on
  FAILED/CANCELLED/PARTIALLY_COMPLETED. Note: a pre-run checkpoint
  bumps the revision even for runs that fail immediately (fresh scene
  0→1 on an Ollama-down run — visible live in the status bar).
- **Restore:** `GET /api/v1/scenes/{id}/versions` (newest first,
  metadata only) and `POST
  /api/v1/scenes/{id}/versions/{versionId}/restore` (requires current
  `expectedRevision` in body or query — stale → 409
  `STALE_REVISION`; restores as a **new revision**, history
  append-only; unknown/cross-scene version → 404; cross-owner → 404;
  broadcasts VERSION_RESTORED). No Flyway migration was needed (no
  schema change). Full contract: `docs/api-contracts.md`.
- **Undo/redo decision: YES, feasible and small — no new backend work
  needed.** Undo = restore the previous version; redo = restore the
  undone-from version (frontend tracks the version id in a client-side
  stack). Caveats: undo creates a new revision (address versions by
  id, never revision number); blocked during active runs (409) and
  requires current `expectedRevision`. **UI work is not wired yet —
  Undo/Redo stays visibly DISABLED** (frontend follow-up, not done
  in Day 4).
- **Active-run guard (backend, both directions proven):** human
  mutations (object add/patch/delete, room, material, lighting,
  full-document PUT, checkpoint, restore) are rejected with 409
  `{"code":"ACTIVE_AGENT_RUN","runId","sceneId",…}` while a run is
  QUEUED/RUNNING/VALIDATING. Reads (GET scene/versions, validate) are
  not blocked. Agent-vs-human distinction: a **thread-local execution
  context** (`common/AgentExecutionContext`), set in exactly two
  funnels — `SceneMcpTools.guard()` (every MCP tool call) and the
  orchestrator's pre/post-run checkpoints — cleared in `finally`.
  Chosen over threading a boolean through all 10 domain methods to
  avoid churning every call site and a forgotten flag; the flag is set
  and read on the same tool-execution thread, and failure mode is
  fail-closed (agent call gets 409, never silently races). The guard
  query goes through a `scenes.ActiveAgentRunChecker` interface
  implemented by `agent.AgentRunActiveChecker`, so the scenes package
  never imports the agent package.
- **Auth audit:** register/login/BCrypt/JWT still hold; every
  protected route needs JWT (only auth/health/actuator/`/ws`
  handshake + OPTIONS are permit-all); ownership enforced in services
  with cross-owner → 404 everywhere; MCP tools take no `userId`
  (asserted against the live tool registry — none of the 9 schemas
  contains `userId`); STOMP CONNECT still requires a valid JWT. Gaps
  closed with new tests: project-scoped asset list/create cross-owner
  (404) and versions list/restore cross-owner (404).
- **Compose:** Postgres `127.0.0.1:5432:5432` and Redis
  `127.0.0.1:6379:6379` (host-reachable, never LAN-exposed; only
  backend :8080 and frontend :4200 published beyond host). Added
  `AGENT_MCP_BASE_URL=http://backend:8080` to the backend service
  (service-name resolution inside Compose); the `[::1]:8080` default
  still applies for local dev. Validated by YAML parsing only
  (Docker blocked in this VM). Behavior documented in
  `docs/agent-runs.md` ("Which mcp-base-url applies where").

### Live verification on merged main (2026-11-30)

Real browser (Playwright Chromium, demo login, throwaway projects —
deleted afterwards, HTTP 204/404 confirmed) + raw STOMP probe over
Node's WebSocket against the merged backend (:8080) and frontend dev
server (:4200). **Console errors: 0. Page errors: 0. Failed requests:
0** (both runs).

- **Two tabs, same user:** tab A added a Door from the asset library;
  tab B showed it with **no refresh** — hierarchy "Door", viewport
  renders the door, status bar `Backend: connected · Live: connected ·
  Revision: 1 · Objects: 1`. Screenshot `33-two-tab-live.png`.
- **Agent run live over the socket (Ollama down):** raw STOMP probe
  observed `AGENT_STARTED` then `AGENT_FAILED` in order (0 tool
  calls, `durationMs` 1994, verbatim "Ollama is unavailable" error),
  plus the pre-run checkpoint `SCENE_SAVED` (rev 2) between them. The
  panel showed the FAILED badge + verbatim error, no success toast.
  Screenshot `34-agent-panel-live.png`. The panel's "live updates"
  indicator was sampled while a run was active in a focused follow-up
  probe and shown ("live"); reading it after terminal shows neither
  indicator (sampling artifact, not a bug).
- **Unauthorized user:** with `/user/queue/errors` subscribed first,
  SUBSCRIBE to another user's project topics returned two `FORBIDDEN`
  messages (`"Project not found or not owned by the authenticated
  user: …"`), one per topic. A subsequent real mutation produced no
  leaked event for that user. REST GET as the other user → 404.
  (First probe read `false` only because it subscribed to the error
  queue after the rejected topics — the rejection had already been
  sent; re-probed with the correct ordering.)
- **Disconnect + reconnect:** tab B reloaded after the run and the
  second add — status bar `Revision: 3 · Objects: 2`, state recovered
  from REST. (The merge script's first check expected Revision: 2;
  the correct value is 3 — the pre-run checkpoint took rev 2, the
  Window add took rev 3.)
- **Multi-browser sync (Task 7):** verified as the two-tab test
  above — an edit in one tab appears live in the other (same user,
  no CRDT).

### Merge notes (coordinator)

- Worker C's branch carried stub realtime classes (interface
  publisher, String timestamp); the merge kept Worker A's real classes
  and rewrote the single `VERSION_RESTORED` call site to the shared
  `publish()` helper. Two test adaptations were needed: the recording
  publisher became a `@Primary` subclass override of the real class,
  and the guard tests filter `VERSION_RESTORED` out of the now
  multi-type published-event list.
- The race test's `TestTransaction.end()` commits its fixture, which
  poisoned the class's fixed-email setup (`domain@test.local` →
  duplicate-register 409 on re-runs); setup now uses a unique email
  per test.
- `pkill -f "spring-boot:run"` matches the invoking shell's own
  command line and kills it — use a self-excluding pattern
  (`spring-boot:ru[n]`) or kill by PID.

## Research harness + performance (merged to main 2026-11-30)

Branch `feature/research-harness-perf` (from `a4bf121`), merged to main 2026-11-30 — no GitHub push. Backend **86/86**, frontend **135/135** (was 133; +2
reconnect-recovery tests, see below).

### A-vs-B research evaluation harness (`benchmarks/`, `docs/research-evaluation.md`)

- `benchmarks/run_evaluation.py` (stdlib-only Python 3): compares
  **A — direct LLM scene JSON** (one Ollama chat call emitting a full
  scene document, PUT + scored by the backend's own `validate_layout`)
  against **B — MCP agentic** (the Day 3 orchestrator via
  `POST .../agent-runs`, metrics from the run row, tool calls, persisted
  scene, final validation). Same model (default `qwen2.5:7b`), same live
  catalog, same constraints (meters/radians, room bounds, revision
  discipline). The 5 Day 3 prompts are the prompt set
  (`benchmarks/prompts.json`); p3/p5 edit the p1 living room, p4 starts
  from a deliberately colliding scene. Metrics per prompt per approach:
  created objects, invalid asset refs, collisions, boundary violations,
  unsupported placements, warnings, success (1 only if finished AND
  final validation VALID), duration, tool calls, corrections.
  Fixed 17-column CSV + JSON under `benchmarks/results/`.
- Modes: `dry-run` (no network, canned fixtures), `stub` (deterministic
  scripted stand-in for the model; B replays the orchestrator's MCP tool
  sequence over the real `/mcp` endpoint), `live` (real Ollama +
  backend). **Live execution is PENDING** — Ollama is absent in this VM,
  so `live` preflights Ollama and, when unreachable, writes all rows
  `PENDING` with the reason and exits 2; no numbers are fabricated.
  Verified: `live` with Ollama down → exit 2, 2 PENDING rows for p1.
- **Stub verified against the live backend** (2026-11-30): 10/10 rows
  `COMPLETED`, final validation `VALID` on all 10, 0 collisions / 0
  boundary violations / 0 invalid asset refs; stub-A 504–1,198 ms per
  prompt, stub-B 788–2,627 ms with 5–13 tool calls. Results:
  `benchmarks/results/eval-stub-verify.csv` (+ `.json`). These are
  harness smoke-test numbers (`model="stub (no live model)"`), not
  model results — the stub scenes are valid by construction.
- The stub run caught and fixed three real harness bugs (not app bugs):
  full-document PUT lives on the project-scoped route
  (`/api/v1/projects/{id}/scenes/{id}` — PUT on `/api/v1/scenes/{id}`
  is a 500 "method not supported"); the MCP `notifications/initialized`
  must be sent with NO id (with an id the server 400s); `/mcp`
  `tools/call` returns SSE (`text/event-stream`, one `data:` line, stream
  left open) — the harness now reads the first `data:` frame and closes
  the connection instead of reading to EOF. Also found while debugging:
  `GET /api/v1/scenes/{id}` returns a wrapper (`state` holds the
  document) and the scene JSON Schema requires `sceneId` + `units`
  (the harness injects both on PUT).

### Performance observations (measured 2026-11-30 on this VM — not Sai's Mac)

Hardware: 4 vCPU (1.5 shared), ~8 GB RAM VM; Postgres/Redis local on
`::1`; backend `./mvnw spring-boot:run`. These numbers describe this VM
only — headless SwiftShader rendering is not representative of the Mac,
and no render-load measurement was taken this session (see below).

- **Backend full suite: 86/86, 0 failures, wall 124,098 ms (~2m 04s)**
  (`./mvnw test`, this branch).
- **Frontend suite: 135/135, 14 files, wall 35,316 ms** (vitest, this
  branch, `node_modules` symlinked from the main workdir — the worktree
  has no `node_modules` of its own, it is untracked).
- **Frontend production build: exit 0, wall 92,127 ms** (bundle
  generation 71.96 s), **no budget warnings**. Initial total 440.83 kB
  raw / 110.07 kB transferred; lazy editor chunk (Three.js) 736.50 kB
  raw / 152.63 kB; main 349.79 kB / 93.09 kB; styles 56.45 kB / 5.64 kB.
- **Scene save latency, live backend** (10-object living room, 5/3
  samples each, this VM): full-document PUT median **97 ms**
  [70, 80, 97, 116, 190]; object PATCH median **97 ms**
  [95, 96, 97, 140, 196]; POST validate median **202 ms**
  [115, 202, 289]; POST create-room median **218 ms** [191, 218, 299].
  (Side observation: moving the sofa into the coffee table mid-script
  correctly produced `INVALID` with a 0.450 m collision + suggestion —
  the validator caught the script's own bad move.)
- **Rendering — verified in code, not re-measured live:** `RenderingService`
  disposes correctly on delete — `removeObject()` traverses the object
  (Mesh or asset Group) and calls `geometry.dispose()` +
  `material.dispose()` per mesh, and `dispose()` removes every object
  that way plus disposes gizmo/orbit/renderer and the selection box;
  `loadScene()` removes (and therefore disposes) all objects before
  rebuilding. **No geometry/material reuse:** every `addObject` builds
  fresh geometries/materials (`createGeometry` per primitive,
  `buildAssetGroup` per asset — a second sofa allocates a second set of
  geometries); `updateObject` reuses the existing mesh/material in place
  (mutates color/metalness/roughness, never reallocates). Reuse was NOT
  added: sharing geometries across objects would make per-object dispose
  unsafe, and the leak it would fix is unmeasured — object counts here
  are small (see below). Trivial gap fixed: `removeObject` now also
  deletes the mesh's entry from `originalEmissive` (uuid-keyed highlight
  map), which previously kept one entry per removed object forever.
  Incremental updates hold: `syncScene()` keeps a per-object JSON
  signature and only calls `updateObject()` for changed objects; the
  realtime service applies remote events incrementally at revision
  local+1 and never rebuilds the scene per event.
- **Object counts:** the viewport was verified live in Days 2–4 at 7
  (demo scene) to ~10 objects (furnished 6×5 room, VALID); no stress
  test beyond that was run this session, and no FPS/frame-time numbers
  were taken — headless SwiftShader timings would not represent the Mac
  anyway. A render-load check (e.g. 30/50/100 objects, frame time in a
  real browser on the Mac) is a remaining gap, not a claim.
- **Persist-on-meaningful-edits — verified in code** (live drag evidence
  is Day 2's: 1 PATCH per whole drag): `onTransform` (gizmo
  `objectChange`, i.e. every mousemove) only applies the transform
  locally via `state.applyTransform`; `onTransformEnd` (gizmo
  `dragging-changed` → false, i.e. mouse-up) calls
  `sync.persistTransform` once through the serial mutation queue
  (one PATCH with the current `expectedRevision`); a drag ending after
  an agent run starts is deliberately left locally dirty, not persisted.
  No per-mousemove persists exist on any path (properties-panel
  color/sliders preview locally on `input`, persist on `change`; the
  panel skips persists when the value is unchanged).

### Test-gap coverage (this worker)

- **Closed — WS reconnection recovery** (`realtime.service.spec.ts`,
  +2 tests, frontend 133 → 135): the suite already covered reconnect
  *configuration* (exponential backoff 1 s → 30 s cap, 10 s heartbeats,
  JWT CONNECT header, real-STOMP CONNECT/subscribe/MESSAGE) and the
  *state* on close (`reconnecting`), but never a reconnect itself. New:
  close → reconnect → all 3 topics re-subscribed and an
  `OBJECT_UPDATED` at local+1 applies incrementally with no REST reload;
  an `eventId` seen before the disconnect is still deduped after the
  reconnect (no double-apply).
- **Audited, no gap:** backend scene creation/mutation/revision-conflict
  coverage is already complete — create/get/save rev 0→1 + version rows,
  stale 409 (service + HTTP, structured with `currentRevision`), invalid
  400s, full object lifecycle, concurrent same-revision mutations →
  exactly one success + one 409 (never 500). No new backend tests added;
  nothing duplicated.
- **Remaining gaps (not faked):** render-load stress (object counts /
  frame time beyond ~10 objects, real browser on the Mac); disposal of
  removed objects has no unit test (needs WebGL — the rendering spec
  only covers static geometry math); live-model behaviour of all 5
  prompts (Ollama absent — see above). Concurrent-run rejection,
  pre-run checkpoint, templates/import, undo/redo/export UI belong to
  other Day 5 workers and were not touched.

## Final audit — backend fixes (verified 2026-11-30)

Branch `feature/final-audit-fixes`, merged to main 2026-11-30 (local only, no GitHub push). Backend **91/91 tests** (86 at Day 4 + 5 new), full suite
re-run on the branch (see Tests table). No frontend changes, no schema
changes, no Flyway migration.

- **Concurrent runs rejected (was a Day 4 follow-up):**
  `AgentRunService.createRun` now checks for an active
  (QUEUED/RUNNING/VALIDATING) run on the scene and rejects a second
  create with 409 `ACTIVE_AGENT_RUN` carrying the active run id
  (the existing structured body — same code the human-mutation guard
  already returns). Creation is serialized on a per-scene in-memory
  lock, so two concurrent creates cannot both pass the check on one
  instance. New `AgentRunConcurrencyTest` (4 tests, stubbed LLM held
  in RUNNING): second run → 409 naming the active run, first run
  untouched; a new run is accepted once the previous one is terminal.
- **Pre-run checkpoint no longer bumps the revision on an Ollama-down
  run:** `AgentRunService` probes Ollama before the checkpoint —
  `AgentLlmClient.reachabilityError()` (new default: reachable), with
  the production check in `OllamaAgentLlmClient` (short-timeout GET of
  `{ollama-base-url}/api/tags`, 2 s connect / 3 s request; any 2xx =
  reachable, anything else = the same "Ollama is unavailable" error
  the model call produces). An Ollama-down run now ends FAILED with 0
  tool calls and the scene revision untouched (fresh scene stays 0, 1
  version row). New test `AgentRunApiTest.
  ollamaDownRunLeavesRevisionUnchanged` proves it. The probe only
  covers "Ollama already down at run start": Ollama going down between
  probe and first model call, or Ollama up with the model missing,
  still fails after the checkpoint — `AgentRunCheckpointTest.
  failedRunWritesOnlyPreRunCheckpoint` now documents that it models
  exactly this residual case (stub reports reachable, first call
  fails; revision 0 → 1 from the checkpoint).
- **Scene/project delete during an active run rejected (was
  unguarded, quiet-abort only):** `SceneDomainService.delete` now runs
  the same `checkHumanMutationAllowed` guard as human mutations, and
  `ProjectService.delete` (new deps: `SceneRepository` +
  `ActiveAgentRunChecker`) checks every scene of the project — either
  returns 409 `ACTIVE_AGENT_RUN` naming the blocking run and scene.
  Cancel the run first, then delete. Covered by
  `AgentRunConcurrencyTest` (delete scene → 409, then 204 after the
  run is terminal; same for project delete). The `RunGoneException`
  quiet-abort path is kept as the backstop for a run created in the
  tiny check-then-delete window.
- **`save_scene` description not persisted — DOCUMENTED ONLY, no
  change:** confirmed `docs/mcp-tools.md` §8 already states the
  description is validated/returned/logged but not persisted because
  `scene_versions` has no description column by design. No schema
  change, per the audit brief.
- **Verification hazard found (environmental, not code):** the first
  full-suite run on this branch reported 91 run / 0 failures / 6
  errors — all `SceneVersionAndGuardTest` context-load failures with
  `FATAL: remaining connection slots are reserved` from Postgres
  (`max_connections` 100). A parallel worker's surefire JVM
  (`scenemind-ai-templates/backend`, started 10:17) was running its
  own suite against the same Postgres at the same time; combined
  Hikari pools exhausted the slots. Re-ran after that JVM exited
  (1 connection left): **91/91, BUILD SUCCESS**. Lesson for parallel
  workers sharing one Postgres: stagger full-suite runs, or the
  context that loads last fails on connections, not on code.

### Remaining known limitations (after this audit)

- Single-instance guards: the second-run 409 and the delete 409 are
  airtight on one backend (per-scene lock + committed-row check) but
  best-effort across two backend instances — no DB-level guard (a
  partial unique index on `agent_runs` for active statuses would close
  it). The deployment runs a single backend. Documented in
  `docs/agent-runs.md`.
- Pre-run probe gap (above): Ollama failing between probe and first
  model call, or a missing model, still bumps the revision via the
  checkpoint.
- Probe log noise in this VM: the sandbox answers the probe's GET to
  `localhost:11434` with a malformed chunked response, so the JDK
  HttpClient prints an `IOException: chunked transfer encoding …
  EOF reached while reading` stack trace to stderr once per
  Ollama-down run start. Harmless (caught, run still fails cleanly
  with the clear error) — not an app failure.

## Day 1 — Foundation + interactive 3D editor (verified 2026-11-30 ~01:10 EST)

- **Backend boots and serves** (port 8080): `GET /api/v1/health` →
  `{"status":"UP","postgres":"UP","redis":"UP","flyway":"UP","ollama":"DOWN: ..."}`;
  `GET /actuator/health` → `{"status":"UP"}`.
- **Flyway V1** applied: `users, projects, scenes, assets, scene_versions,
  agent_runs, agent_tool_calls` (UUID PKs, FKs, indexes, JSONB `state`).
- **Auth:** register/login (BCrypt + JWT, 8h TTL), `GET /api/v1/auth/me`;
  duplicate register → 409, wrong password → 401, unauthenticated → 403.
- **Projects CRUD** (owner-scoped; cross-owner access → 404).
- **Scenes CRUD + save:** create starts at revision 0 with an empty scene
  document; PUT of the full document validates against the JSON Schema,
  bumps revision server-side, writes a `scene_versions` row; stale revision
  → 409; invalid document / sceneId mismatch → 400. Verified live:
  save rev 0 → 1, replay of rev 0 → 409, 2 version rows.
- **Demo seed (live-verified):** demo user `demo@scenemind.local` /
  `DemoPass123!`, project "Demo Studio", scene "Studio Scene" (revision 0)
  with 7 objects — Floor (plane 10×10), Table (box, wood #8b5a2b),
  Chair Left, Chair Right (boxes), Column (cylinder, grey), Decor Sphere
  (blue, on the table), Roof Cone (orange); directional light [5,8,5] with
  shadows, ambient 0.6, grid visible/20. Seeder is idempotent and skipped
  under `test`.
- **Agent/Ollama fail-soft:** `POST /api/v1/agent/chat` → 503 with a clear
  message while Ollama is unreachable; nothing else breaks.
- **WebSocket:** STOMP `/ws` configured; CONNECT requires a JWT
  (whitespace-trimmed Bearer); unauthenticated CONNECT is rejected.
  No business events yet — handshake only.
- **Frontend:** Angular 22 + Three.js editor renders in a real browser,
  0 console errors; demo scene renders, edits persist with the revision
  guard (stale save → 409).
- **Compose:** `infrastructure/docker-compose.yml` validated by YAML
  parsing only (see Known issues).

## Day 2 — Scene engine, asset library, MCP server (verified 2026-11-30)

### Scene domain service + object APIs + spatial validation

- **SceneDomainService** (`com.scenemind.scenes`): the single authority
  for scene mutation — create/retrieve scene, add/update/remove object,
  createRoom, updateMaterial, updateLighting, full-document save. Every
  mutation takes `expectedRevision`, runs in one transaction (apply to
  JSONB, bump revision server-side, write a `scene_versions` row); stale
  revision → structured 409 `{code: "STALE_REVISION", message,
  currentRevision}`. `SceneService` is a thin facade over it; no
  duplicated logic. Object defaults: omitted rotation/scale/visible/
  material filled in; asset objects get dimensions from the catalog.
- **Object REST APIs** (all owner-scoped, JWT as Day 1), each as
  `/api/v1/scenes/{id}/...` plus the project-scoped mirror
  `/api/v1/projects/{projectId}/scenes/{sceneId}/...`:
  `GET /api/v1/scenes/{id}` (full document + revision),
  `POST .../objects` → 201, `PATCH .../objects/{objectId}` (partial
  merge, unspecified preserved), `DELETE .../objects/{objectId}` (body
  or `?expectedRevision=`), `POST .../validate`, and
  `POST .../room` (extra, needed by the frontend room UI — documented
  as an addition). 400 on non-finite numbers, non-positive
  dimensions/scales, unknown assetId, malformed UUIDs. Day 1 `PUT`
  full-document save verified still working after object ops.
- **Room construction**: Floor plane at y=0 + Wall North/South/East/West
  boxes on the floor edges (North/South span width + 2×thickness,
  East/West span depth), no ceiling by default (optional flag adds a
  Ceiling plane); second call replaces the room in one revision bump.
  Convention documented in `docs/scene-schema.md`.
- **Spatial validation** (`com.scenemind.spatial`): world-space AABBs
  (Euler XYZ, R = Rx·Ry·Rz, pivot = geometric center); collision vs
  contact via `scenemind.spatial.contact-tolerance` (default 0.02 m);
  floor contact valid, resting-on-another-object valid, overhang =
  PARTIAL_SUPPORT warning, floating = UNSUPPORTED_PLACEMENT error;
  furniture–wall intersection = out-of-bounds; architectural geometry
  never collides with furniture. Deterministic 0.25 m grid
  candidate-position search (north→south, west→east, first fit) returns
  a position or null. `POST .../validate` → `{status:
  VALID|WARNING|INVALID, issues[], suggestions[]}`.
- **Asset catalog**: Flyway V2 seeds `asset_catalog` with the 15
  procedural assets (dimensions width×height×depth, license
  `Procedural (SceneMind, CC0)` on each); `GET /api/v1/assets`
  (`?category=` filter) and `GET /api/v1/assets/{id}` serve it.
- **SceneValidator tightened**: non-finite numbers rejected everywhere;
  scale components must now be positive (was: non-zero).
- **Live verification** (backend on :8081, demo user, scratch project
  deleted afterwards): room → 5 objects rev 1; two sofas at the same
  spot → validate INVALID/COLLISION with suggestion
  `[-3.75, 0.425, -4.3]`; PATCH to the suggestion → VALID; stale rev →
  409 with `currentRevision: 3`; 5 `scene_versions` rows for the 5
  mutations; `GET /api/v1/assets` returns all 15.

### Genuine MCP server (integrated, Streamable HTTP)

- **Server:** Streamable HTTP at `POST/GET/DELETE /mcp`, served by the
  backend itself (no separate jar/process — the Day 1 stdio `mcp-server`
  module was removed cleanly, including its Compose mount/env and doc
  references). 8 tools — `get_scene_context`, `search_assets`,
  `create_room`, `add_object`, `update_object`, `remove_object`,
  `validate_layout`, `save_scene` — all delegating to the same
  `SceneDomainService` the REST controllers use; JWT required, the
  authenticated user is captured into the MCP transport context (tools
  take no `userId`); stale `expectedRevision` → structured
  `STALE_REVISION` error with `currentRevision`. `GET /api/v1/mcp/tools`
  lists the same 8 from the server's live tool registry.
  `validate_layout` folds in the former `scene.validate` (schema
  re-check + spatial validation). `save_scene` checkpoints via a new
  `SceneDomainService.checkpoint` (new `scene_versions` row + revision
  bump). Full tool schemas + examples + a live transcript:
  `docs/mcp-tools.md`.
- **Version finding:** Spring AI 1.0.x pins the MCP Java SDK at 0.10.0,
  whose WebMVC transport is SSE-only; Streamable HTTP needs SDK 0.11.0.
  Spring AI went 1.0.0 → 1.0.1 (patch, still Boot 3.4.x) with the SDK
  overridden to 0.11.0 in `backend/pom.xml`, and the server is hand-wired
  in `McpServerConfig` (Spring AI 1.0.1 only auto-configures SSE, and its
  auto-config would also build a second stdio server — both auto-configs
  are excluded in `application.yml`). Documented in AGENTS.md.
- **Verification client:** `McpVerificationClientTest` runs the 10-step
  sequence over the real protocol — connect, discover tools,
  get_scene_context, create_room, search sofa, add sofa, update sofa,
  validate, save, REST GET confirms the persisted result. Live
  transcript (backend :8081, demo user, scratch scene): `initialize` →
  server `scenemind-mcp-server` 0.1.0; `tools/list` → all 8;
  create_room → rev 1, 5 objectIds; add sofa → rev 2; update → rev 3,
  position `[1, 0.425, -1]`; validate → VALID; save → rev 4,
  checkpointId `5d8f6194-...`; stale create_room (rev 0) →
  `isError=true {"error":{"code":"STALE_REVISION","status":409,
  "currentRevision":4}}`; final REST GET → rev 4, 6 objects
  (Floor, 4 walls, Sofa); unauthenticated `POST /mcp` → 403.

### Frontend — asset library, rooms, persistence

- **Asset library:** 15 catalog assets with real rendered thumbnails
  (offscreen WebGL, fixed 3/4 angle, cached data URLs), search
  (name/description/tags) and 8 category chips. Verified live:
  15 cards, 15 data-URL thumbnails, search "chair" → 3, category
  Living → 4, Bedroom → Bed only.
- **Asset builders:** one grouped-primitive builder per asset
  (`core/assets/asset-builders.ts`); every builder returns a Group with
  >1 mesh and exact catalog bounding-box dimensions, centered on the
  pivot. Sofa = base + back + 2 arms + 2 cushions + 4 legs; bed = frame
  + mattress + 2 pillows + headboard + blanket; bookshelf = frame + 4
  shelves + books; etc.
- **Rendering:** `RenderingService` renders asset Groups (recursive
  picking, per-mesh selection highlight, gizmo attach), primitive
  meshes unchanged.
- **Drag-end persistence:** a gizmo drag persists once via PATCH on
  mouse-up (never per mousemove); local revision adopted from every
  mutation response; on 409 the scene reloads from GET with the toast
  "Scene changed elsewhere — reloaded latest revision". Live: drag
  moved sofa X −1.4 → 0.802 with exactly 1 PATCH for the whole drag,
  rev bumped, GET confirms the new position.
- **Room builder UI:** 6 × 5 × 2.7 m defaults, 0.15 m walls, hex
  material defaults `#9c7b54` / `#ddd6c9`, confirm-to-replace, Hide
  walls toggle (hides, never deletes). Room membership remembered from
  the create response + localStorage; a lone "Floor" plane (seeded demo
  scene) is NOT treated as a room.
- **Validation tab:** server validation via POST .../validate with
  status badge, issues + suggested corrections, and
  "Move to suggested position" where the backend returns one;
  loading/failure states shown.
- **Spawn placement:** adding an asset scans a 0.25 m grid inside the
  room bounds and picks the first position whose AABB hits no furniture
  AABB and no wall (backend validator's convention: pivot = geometric
  centre, 0.02 m contact tolerance). No free position falls back to the
  old default with a clear toast. Live: Sofa → Coffee Table → Television
  added with no manual moves, Validation tab reports VALID.
- **Error handling:** every Day 2 call that fails shows a toast/error
  text — nothing fails silently. The backend status dot flips to
  "unreachable" only on a network failure (status 0), not on a 5xx.
- **Full-document Save** unchanged (PUT, Day 1 route).

### Final live verification on merged main (2026-11-30)

Real browser (Playwright Chromium, demo login, throwaway scenes —
Studio Scene untouched at rev 0, 7 objects throughout):

- Room created with shipped defaults → rev 0→1, Floor + 4 walls.
- Library: 15/15 thumbnails load (`naturalWidth > 0`), search + filters
  correct. 0 console errors from these flows.
- Sofa + Coffee Table + Television added via the library, no manual
  moves → Validation tab VALID; positions Sofa `[-1.75, 0.425, -1.8]`,
  Coffee Table `[-0.15, 0.225, -1.95]`, Television
  `[1.125, 0.375, -2.21]`.
- Deliberate sofa/coffee-table overlap → INVALID with 3 issues
  (floating, 0.450 m intersection, 0.080 m sofa–TV intersection);
  "Move to suggested position" → VALID, rev bumped.
- Save → refresh → scene byte-identical (rev + objects + positions).
- Hide walls hides walls only (still in the scene via API); unhide
  restores them.
- MCP verification client green on merged main; `GET /api/v1/mcp/tools`
  lists exactly the 8 tools; unauthenticated `POST /mcp` → 403.
- Screenshots: `work/screenshots/11-asset-library.png`,
  `12-furnished-room.png`, `14-sofa-selected.png`, `15-sofa-moved.png`,
  `16-after-refresh.png`, `17-day2-room.png`, `18-day2-furnished.png`,
  `19-day2-validation.png`, `20-day2-after-refresh.png`,
  `21-hide-walls.png`, `22b-sofa-focused-drag.png`,
  `23-room-defaults-fixed.png`, `24-thumbnails-fixed.png`,
  `25-validation-fix.png`, `26-validation-valid.png`,
  `27-spawn-placement.png`.

## Tests

Backend `cd backend && ./mvnw test` — **Tests run: 112 expected, to be confirmed by the merged-main run** (86 at Day 4 + 21 templates/import + 5 final-audit: 4 concurrency + 1 Ollama-down revision test; branch suites were 107/107 and 91/91 respectively, full suite re-run on merged main pending.)

| Test class | Tests | Covers |
|---|---|---|
| `FlywayMigrationTest` | 1 | All 7 tables exist, Flyway history, `scenes.state` is JSONB, V3 agent-run columns |
| `AuthAndProjectTest` | 5 | Register/login, duplicate 409, unauth 403, wrong password 401, cross-owner 404 |
| `AuthAuditTest` | 3 | Project-scoped asset list/create cross-owner 404, versions list/restore cross-owner 404 |
| `SceneApiTest` | 5 | Create/get/save rev 0→1 + version rows, stale 409, invalid 400, sceneId mismatch 400, asset create |
| `HealthEndpointTest` | 2 | Health endpoint (postgres/redis UP, ollama DOWN), actuator health |
| `OllamaFailSoftTest` | 1 | Chat → 503 while Ollama is unreachable |
| `SceneDomainServiceTest` | 8 | add/update/remove object, stale 409 + currentRevision, invalid input 400s, room build + replace, material/lighting, concurrent same-revision mutations → exactly one success + one stale 409 (never 500) |
| `SceneEventTest` | 5 | Mutation → OBJECT_ADDED/UPDATED/REMOVED + SCENE_UPDATED/SCENE_SAVED on scene-events, validate → VALIDATION_COMPLETED on validation-events, agent run → AGENT_STARTED then AGENT_FAILED (Ollama down), Redis round-trip exactly-once on duplicate eventIds, non-owner SUBSCRIBE rejected FORBIDDEN + no leak, stale 409 / invalid 400 emit nothing |
| `SceneVersionAndGuardTest` | 6 | Versions list newest-first, restore creates a new revision + VERSION_RESTORED published, restore stale 409 / unknown 404 / cross-scene 404, human mutation blocked 409 ACTIVE_AGENT_RUN during an active run, agent-context call allowed |
| `AgentRunCheckpointTest` | 2 | Pre-run checkpoint before any tool call, post-run checkpoint on COMPLETED only |
| `SpatialValidationServiceTest` | 14 | sofa–sofa collision, floor contact, lamp-on-table, out-of-bounds, wall hit, invalid scale, unknown asset, non-finite coords, floating, partial support, architectural exclusion, candidate free spot / null in full room / null without floor |
| `SceneObjectApiTest` | 8 | full object lifecycle over HTTP, structured 409, invalid 400s, room + validate, collision over HTTP, project-scoped mirror, catalog (15 items, sofa dims, category filter), cross-owner 404 + Day 1 PUT compat |
| `McpClientListsToolsTest` | 2 | Real MCP client lists exactly the 9 tools over Streamable HTTP; REST `/api/v1/mcp/tools` returns the same 9 from the live registry; unauthenticated MCP + REST access rejected |
| `McpServerToolsTest` | 13 | All 9 tools over the real protocol: happy paths, stale-revision errors, invalid-argument errors, update preserves unspecified properties, collision detection, cross-owner 404, warm-lighting apply + partial-update preservation |
| `McpVerificationClientTest` | 1 | 10-step verification sequence over the real protocol |
| `McpAgentClientTest` | 1 | Agent's genuine MCP client over the real protocol: discover 9 tools, context → search → add → validate → save, persisted scene confirmed via REST; stale revision is a structured outcome |
| `AgentRunApiTest` | 6 | Create → 202 QUEUED → FAILED with the clear Ollama-unavailable error (Ollama down), rows persisted; Ollama-down run leaves the scene revision unchanged (no pre-run checkpoint); cross-owner 404; cancel-on-terminal 409; blank prompt 400; scene run list |
| `AgentRunConcurrencyTest` | 4 | Second run on a scene with an active run → 409 ACTIVE_AGENT_RUN naming the active run; new run accepted once the previous run is terminal; scene delete and project delete during an active run → 409, succeeding once terminal |
| `AgentRunOrchestratorTest` | 3 | Stubbed LLM, real MCP: stops at max-tool-calls; invalid args + unknown tool recorded not executed (scene untouched); cancel of a RUNNING run keeps the tool calls made so far |
| `CollisionCorrectionTest` | 1 | Collision-correction round-trip over the real MCP client, no model: two sofas collide (INVALID, 0.850 m) → suggested position → move → VALID, persisted scene confirmed via REST |
| `SceneTemplatesTest` | 7 | Each template builds and validates VALID through SpatialValidationService; per-template contents (living room sofa/table/TV/2 plants + warm lighting, office 4 desks/4 chairs/bookshelf, bedroom bed/cabinet/lamp/plant); catalog-only assets with exact catalog dimensions, floor-rest heights; unknown slug rejected |
| `SceneImportApiTest` | 10 | Export → import rev 0→1, re-import rev 1→2 with matching content, 3 version rows; cross-scene import normalizes sceneId/name; bad schema 400, collision 400, unknown asset 400, missing expectedRevision 400, stale 409, cross-owner 404, unknown scene 404, project-scoped mirror |
| `TemplateApiTest` | 4 | GET /api/v1/templates lists 3 in definition order with slugs/sceneIds; every listed scene opens as a normal scene; empty when unseeded; unauthenticated 403; another user's "Templates" project is not the demo user's |

Frontend `cd frontend && npm test -- --watch=false` — **Tests: 135
passed, 0 failed (14 files).** Build passes (`npm run build`) with no
budget warnings.
New in Day 4: realtime service (STOMP connect/subscribe/dedup/
revision-mismatch reload/incremental apply), scene-sync mutation
serialization (concurrent transform+duplicate run sequentially,
save waits behind a queued mutation), panel guard tests, property
persistence guards. New in the research-harness work (Worker D):
realtime reconnect recovery — re-subscribe on reconnect + incremental
apply after recovery, and dedupe surviving a disconnect (+2 tests,
133 → 135).

## Bugs found and fixed during Day 2 verification

1. **Plane half-extents:** the validation service first treated a plane
   as an XZ slab (`[w/2, 0, h/2]`), which made the rotated floor's AABB
   degenerate — everything looked out-of-bounds and the candidate
   search returned null. Fixed: a plane's local frame is XY with zero
   thickness in Z (`[w/2, h/2, 0]`), like three.js PlaneGeometry; the
   -π/2 X rotation lays it flat.
2. **Room-builder defaults rejected:** the form shipped colour-name
   defaults (`wood`/`plaster`) the backend validator rejects with 400.
   Defaults are now `#9c7b54` / `#ddd6c9`, inputs labelled as hex
   colours with a `#rrggbb` placeholder, non-hex input rejected
   client-side. Backend validator untouched.
3. **Asset thumbnails broken:** `thumbnailFor()` returned the server's
   `procedural:<id>` token before consulting locally rendered data
   URLs, and the renderer skipped any asset with a server thumbnail
   set. It now prefers the local data URL and uses the server value
   only for real http(s)/data: URLs. Verified: 15/15 thumbnails load,
   0 console errors.
4. **Validation fix button never rendered:** `suggestionFor()` matched
   on a singular `issue.objectId` that is always undefined, while the
   backend reports `objectIds[]`. It now matches any suggestion whose
   objectId is in `issue.objectIds` (singular kept as legacy fallback).
   Verified: deliberate overlap → INVALID with 2 fix buttons → click
   → VALID.
5. **Spawn placement:** new assets spawned overlapping existing
   furniture (centre + stagger). Adding an asset now scans a 0.25 m
   grid for the first non-colliding position. Verified live: three
   assets added with no manual moves → VALID.
6. **Day 1 fixes (kept):** JSONB mapping (`@JdbcTypeCode(SqlTypes.JSON)`
   on `Scene.state` / `SceneVersion.state`); MCP stdio log pollution
   (logging to stderr — moot now, stdio module removed); MCP client
   timeout raised 15 s → 30 s.

## Known issues / not yet verified

- **Ollama BLOCKED in this VM:** no `ollama` binary; `curl` to
  `localhost:11434` fails (connection refused, exit 7 — nothing
  listening). No model downloaded, none attempted. Client is
  implemented (`OllamaChatModel`, base URL from `OLLAMA_BASE_URL`,
  model `qwen2.5:7b` — **provisional** until a tool-call round-trip is
  verified on Sai's Mac). Health reports `ollama: DOWN` with the
  reason; chat returns 503. To verify on the Mac: `ollama serve`,
  `ollama pull qwen2.5:7b`, then health should show `ollama: UP` and
  chat should reply.
- **Docker Compose NOT run here:** Docker is blocked in the build VM
  (`setns: operation not permitted`). Compose file validated by YAML
  parsing only. Live run happens on Sai's Mac (Ollama on the host, not
  in Compose).
- **Gizmo Y-drift (not fixed, not re-checked in this session):**
  gizmo drags perturb Y slightly (e.g. sofa 0.425 → 0.672 on an X
  drag) — the drag does not stay purely on the grabbed axis. Cosmetic;
  validation correctly flags the resulting float.
- **`save_scene` description not persisted (not re-checked in this
  session):** validated (≤500 chars), returned, and logged, but
  `scene_versions` has no description column by design; documented in
  `docs/mcp-tools.md`.
- **MCP tool results are JSON strings as text content** (`isError`
  flags errors); Spring AI 1.0.x does not populate
  `structuredContent`, so clients parse the text JSON.
- **Harmless console warning:** `THREE.WebGLShadowMap:
  PCFSoftShadowMap has been removed. Using PCFShadowMap instead.`
  (Three.js deprecation notice.)
- **VM reboot ~07:15 UTC 2026-11-30** wiped Postgres data and
  `/root/.m2/settings.xml`; DB was recreated and the stack restarted.
  After a reboot, Maven also needs `-Dmaven.repo.local=
  /home/hatch/.m2/repository` and a settings file with only the
  plain-http proxy entry (the `https`-protocol proxy entry breaks
  Maven TLS to the plain-HTTP proxy port). Durable copy:
  `~/workspace/goals/scenemind-ai-in-5-days/hidden_files/mvn-settings-fixed.xml`
  → restore with `sudo cp <that file> /root/.m2/settings.xml`.
- Agent runs / tool calls: endpoints exist and are verified live
  (async orchestrator + genuine MCP client; a real run against the
  running backend goes QUEUED → RUNNING → FAILED with the honest
  Ollama-unavailable error, 0 tool calls, rows persisted — see
  "Day 3"). No live-model round-trip has run here yet — Ollama is
  still absent in this VM, so the model behavior is covered by
  stubbed-LLM tests only and all 5 verification prompts are
  UNVERIFIED. The A-vs-B harness for running them is built
  (`benchmarks/run_evaluation.py`, `docs/research-evaluation.md`) with
  `live` execution PENDING; `stub` + `dry-run` verified. Assets: no file upload yet. WebSocket: business events
  are live as of Day 4 (see "Day 4"); multi-instance Redis fan-out
  is still unverified.
- **Day 3 toast nit — FIXED in Day 4:** the panel now toasts "Scene
  updated by the agent." only for COMPLETED / PARTIALLY_COMPLETED.
- **Concurrent runs on one scene — FIXED in the final audit:**
  a second run is now rejected with 409 `ACTIVE_AGENT_RUN` (see
  "Final audit — backend fixes"); the old follow-up note is superseded.
- **Scene/project delete during an active run — FIXED in the final
  audit:** delete is now rejected with 409 `ACTIVE_AGENT_RUN` while a
  run is active (cancel first); the `RunGoneException` quiet abort
  remains only as the backstop for a run created in the
  check-then-delete window.
- **Undo/Redo UI is not wired yet:** the backend restore endpoint
  exists and undo/redo is feasible on it (see "Day 4"), but the
  editor buttons stay visibly DISABLED until the frontend wires them.
- **A gizmo drag ending after an agent run starts is left locally
  unsaved (dirty)** rather than persisted — deliberate.
- **`reloadScene()` on a 409/stale event clears selection and dirty
  state** (established Day 2 pattern, accepted).
- **Pre-run checkpoints bump the revision even when the run fails
  immediately — FIXED for the Ollama-down case in the final audit:**
  a run whose Ollama probe fails now ends FAILED with the revision
  untouched (fresh scene stays 0). Residual gap: Ollama failing
  between the probe and the first model call, or a missing model,
  still bumps the revision via the checkpoint (see "Final audit —
  backend fixes").

## Commits (main `b9b8377`, from Day 1 main `63139fe`)

Day 4 branches (all merged with merge commits, no fake history):

- `feature/realtime-events` — `e4a43cc` realtime: event envelope,
  publisher, subscription auth; `f7b9a25` realtime: scene + validation
  + agent event wiring; `d7753f4` realtime: per-instance dedup fix;
  `4f578c3` realtime: end-to-end STOMP event tests and event contract
  docs.
- `feature/checkpoints-guards` — checkpoints, active-run guard, auth
  audit, Compose MCP wiring (4 commits; HEAD `1ca8924`); the branch's
  stub realtime classes were replaced at merge by the real ones from
  `feature/realtime-events`.
- `feature/realtime-frontend` — `28d0aec` deps: add `@stomp/stompjs`
  7.5.0; `be1359a` realtime: STOMP client with dedupe + revision-guarded
  incremental updates; `e23c020` editor: live agent panel, persisted
  property edits, duplicate, active-run lock; `fa3fe15` editor:
  serialize scene mutations and skip no-op property persists.
- Merge-resolution commit `b9b8377` — realtime: merge conflict
  resolution, atomic revision guard, test adaptations (kept the real
  publisher + guard together; `persist()` flushes the version row and
  translates a duplicate-key collision into a clean 409; recording
  publisher + guard-test adaptations; concurrent-revision regression
  test).

Day 2 branches (all merged with merge commits, no fake history):

- `feature/scene-domain-service` — `6f15b8f` scenes: authoritative
  scene domain service with object APIs and spatial validation;
  `e9878bb` tests: domain service, spatial validation and object API
  coverage.
- `feature/asset-library` — `90a4a16` assets: procedural catalog of 15
  assets with grouped-primitive builders and thumbnails; `55b5aab`
  editor: asset library UI, room builder, drag-end persistence, server
  validation; `039779d` editor: room-membership fix, honest
  backend-status, docs.
- `feature/mcp-server-tools` — `70481e9` mcp: Spring AI 1.0.1 with
  Streamable HTTP server starter; drop stdio jar config; `e0f1ede`
  scenes: checkpoint operation writing a version row with a revision
  bump; `04a7960` mcp: integrated Streamable HTTP server with 8 scene
  tools over the domain service; `4d46f67` mcp: real-protocol tests for
  tool discovery, all 8 tools and the verification sequence; `12c2431`
  mcp: remove stdio server module; integrated server is the only MCP
  server; `e1d6d67` mcp: document all 8 tools with live schemas and
  transcript.
- `feature/day2-verification-fixes` — `6611768` room-builder: ship
  hex-colour material defaults accepted by the backend; `826e371`
  asset-library: prefer locally rendered thumbnails over procedural
  tokens; `311bc73` validation-panel: match placement suggestions via
  issue objectIds; `4eb7496` editor: add regression tests for room
  defaults, thumbnails, suggestions; `cb86fc8` docs: record the three
  Day 2 verification fixes in PROGRESS.md.
- `feature/asset-spawn-placement` — `15d7f4e` asset-library: spawn new
  assets at a free grid position instead of overlapping furniture;
  `351d305` docs: record the asset spawn-placement fix in PROGRESS.md.

## Upgrade slice — CV tracking module + collision Web Worker (Dec 22, 2026)

- **`cv-tracking/` Python module** (pure Python, zero required deps):
  constant-velocity Kalman filter, range/bearing EKF, Hungarian
  assignment, multi-object tracker with gating/coasting, simplified
  single-threshold HOTA/IDF1 evaluation (labeled simplified — not
  official benchmark scores), optional OpenCV contour-centroid bridge
  with a pure-Python mask fallback. No ROS, no camera/hardware layer.
- **Collision Web Worker:** all-pairs AABB scan extracted to the pure
  `core/utils/collision-scan.ts`, run off-thread via
  `core/workers/collision.worker.ts` + `CollisionWorkerService`
  (main-thread fallback with identical results when Workers are
  unavailable or error).
- **Verification (build VM):** Python unit tests 16/16
  (`python3 -m unittest discover -s cv-tracking/tests`). Frontend build
  passes and emits the `collision-worker` chunk; Vitest 164/164
  (including 4 new collision-scan tests). OpenCV is not installed in
  this VM, so only its absence/fallback path is exercised here.
  **Not verified here:** in-browser worker runtime behaviour and
  `docker compose up` — developer machine.
