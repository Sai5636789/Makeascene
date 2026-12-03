# PROGRESS — SceneMind AI

Target repo: https://github.com/Sai5636789/Makeascene (public; local build —
pushes happen on Sai's approval, same gate as SyncSpace).
Main: `5643467` (Day 2 complete + verified, 2026-11-30).
GitHub main is at `5b934409` (Day 1 pushed 2026-11-30 ~02:12 EST, issues
#1–#5, PRs #6–#7 merged, 0 open issues) — Day 2 has NOT been pushed yet.
Agent work (this branch, `feature/agent-orchestrator`, from `ca45bb1`):
see "Agent orchestrator + genuine MCP client" below; NOT pushed.

## Agent orchestrator + genuine MCP client (verified 2026-11-30)

Backend-only; no GitHub push, no issues/PRs. Full suite: **68 tests,
0 failures** (58 baseline + 10 new).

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

Branch `feature/agent-panel` (local only, not pushed). The backend
agent-run endpoints were being built in parallel, so the panel was coded
against the fixed contract and has not yet been exercised against a live
backend — real-browser verification is still to come.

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
  **95 passed, 0 failed (13 files)** — was 79 / 11. Build passes with
  no budget warnings.
- **Not yet verified:** no live backend run (agent-run endpoints were
  still being built in parallel); no real-browser render check yet.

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

Backend `cd backend && ./mvnw test` — **Tests run: 68, Failures: 0,
Errors: 0, Skipped: 0. BUILD SUCCESS.** (58 at Day 2 + 10 agent.)

| Test class | Tests | Covers |
|---|---|---|
| `FlywayMigrationTest` | 1 | All 7 tables exist, Flyway history, `scenes.state` is JSONB, V3 agent-run columns |
| `AuthAndProjectTest` | 5 | Register/login, duplicate 409, unauth 403, wrong password 401, cross-owner 404 |
| `SceneApiTest` | 5 | Create/get/save rev 0→1 + version rows, stale 409, invalid 400, sceneId mismatch 400, asset create |
| `HealthEndpointTest` | 2 | Health endpoint (postgres/redis UP, ollama DOWN), actuator health |
| `OllamaFailSoftTest` | 1 | Chat → 503 while Ollama is unreachable |
| `SceneDomainServiceTest` | 7 | add/update/remove object, stale 409 + currentRevision, invalid input 400s, room build + replace, material/lighting |
| `SpatialValidationServiceTest` | 14 | sofa–sofa collision, floor contact, lamp-on-table, out-of-bounds, wall hit, invalid scale, unknown asset, non-finite coords, floating, partial support, architectural exclusion, candidate free spot / null in full room / null without floor |
| `SceneObjectApiTest` | 8 | full object lifecycle over HTTP, structured 409, invalid 400s, room + validate, collision over HTTP, project-scoped mirror, catalog (15 items, sofa dims, category filter), cross-owner 404 + Day 1 PUT compat |
| `McpClientListsToolsTest` | 2 | Real MCP client lists exactly the 9 tools over Streamable HTTP; REST `/api/v1/mcp/tools` returns the same 9 from the live registry; unauthenticated MCP + REST access rejected |
| `McpServerToolsTest` | 13 | All 9 tools over the real protocol: happy paths, stale-revision errors, invalid-argument errors, update preserves unspecified properties, collision detection, cross-owner 404, warm-lighting apply + partial-update preservation |
| `McpVerificationClientTest` | 1 | 10-step verification sequence over the real protocol |
| `McpAgentClientTest` | 1 | Agent's genuine MCP client over the real protocol: discover 9 tools, context → search → add → validate → save, persisted scene confirmed via REST; stale revision is a structured outcome |
| `AgentRunApiTest` | 5 | Create → 202 QUEUED → FAILED with the clear Ollama-unavailable error (Ollama down), rows persisted; cross-owner 404; cancel-on-terminal 409; blank prompt 400; scene run list |
| `AgentRunOrchestratorTest` | 3 | Stubbed LLM, real MCP: stops at max-tool-calls; invalid args + unknown tool recorded not executed (scene untouched); cancel of a RUNNING run keeps the tool calls made so far |

Frontend `cd frontend && npm test -- --watch=false` — **Tests: 79
passed, 0 failed (11 files).** Build passes (`npm run build`).
New in Day 2: asset catalog (9), asset builders (8), scene-state
room/revision (5), scene-sync 409/retry (5), verification-fix
regressions (9), spawn-placement (12).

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
- **Gizmo Y-drift (not fixed):** gizmo drags perturb Y slightly (e.g.
  sofa 0.425 → 0.672 on an X drag) — the drag does not stay purely on
  the grabbed axis. Cosmetic; validation correctly flags the resulting
  float.
- **`save_scene` description not persisted:** validated (≤500 chars),
  returned, and logged, but `scene_versions` has no description column
  by design; documented in `docs/mcp-tools.md`.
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
- Agent runs / tool calls: endpoints now exist (async orchestrator +
  genuine MCP client, see "Agent orchestrator" above); no live-model
  round-trip has run here yet — Ollama is still absent in this VM, so
  the model behavior is covered by stubbed-LLM tests only. Assets: no
  file upload yet. WebSocket: no business events yet (Day 4).

## Commits (main `5643467`, from Day 1 main `63139fe`)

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
