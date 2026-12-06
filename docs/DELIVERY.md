# SceneMind AI — Final Delivery Report

**Date:** 2026-11-30 · **Merged main:** `e7250bd` (merge: undo/redo, scene
export/import, PNG + GLB export, editor polish) · **Repo:**
https://github.com/Sai5636789/Makeascene (local build; pushes happen on
Sai's approval — nothing in this report was pushed to GitHub)

**Verdict, stated plainly:** the build is complete and verified to the
extent this VM allows. Everything that does not need a live Ollama model
passes on the real stack — 112 backend tests, 160 frontend tests, a
17-of-20 E2E run, a real-browser render check with 0 console errors, and
byte-identical persistence across a backend restart. What is **not**
done is anything that needs a live model (all 5 verification prompts,
the A-vs-B live evaluation), a live Docker Compose run, and multi-instance
fan-out. This is **not** production-ready and **not** research-validated:
those claims would need the Mac runs listed under "What remains on Sai's
Mac". One real defect was found in final verification — a missing
`frontend/Dockerfile` that would have broken `docker compose up --build`
— and fixed (the fix itself is unverified until the Mac build runs).

## 1. Completed features

- **Foundation + auth** — register/login (BCrypt + JWT, 8h TTL), `GET
  /api/v1/auth/me`; owner-scoped projects/scenes; cross-owner → 404
  everywhere; health + actuator endpoints. Demo account seeded
  idempotently (`demo@scenemind.local` / `DemoPass123!`, "Demo Studio" /
  "Studio Scene", 7 objects, rev 0).
- **Scene engine** — `SceneDomainService` as the single authority:
  object add/patch/delete, room build/replace (Floor + 4 walls, optional
  ceiling), material/lighting updates, full-document save. Optimistic
  revision (starts 0, +1 per save, stale → structured 409 with
  `currentRevision`); every mutation writes a `scene_versions` row in
  the same transaction; concurrent same-revision mutations resolve to
  exactly one success + one clean 409 (never 500).
- **Spatial validation** — deterministic AABB validation (Euler XYZ,
  pivot = geometric center, 0.02 m contact tolerance): collisions,
  out-of-bounds, floating/partial support, invalid scale/asset/coords;
  `VALID` / `WARNING` / `INVALID` plus suggested corrections from a
  0.25 m grid scan. `POST .../validate` and MCP `validate_layout`.
- **Asset catalog** — 15 procedural assets (Flyway V2 seed), served at
  `GET /api/v1/assets` (+ `?category=`); grouped-primitive builders with
  exact catalog dimensions; real rendered thumbnails; search + category
  filters; free-position spawn (first non-colliding grid cell).
- **Genuine MCP server + client** — integrated Streamable HTTP server at
  `/mcp` (hand-wired, Spring AI 1.0.1 + MCP SDK 0.11.0 override), JWT
  required, 9 tools (`get_scene_context`, `search_assets`,
  `create_room`, `add_object`, `update_object`, `remove_object`,
  `validate_layout`, `save_scene`, `update_lighting`) all delegating to
  `SceneDomainService`; tools take no `userId`. `GET /api/v1/mcp/tools`
  lists the same 9 from the live registry. The agent's `McpSyncClient`
  discovers tools over the real protocol and never calls the domain
  service directly.
- **Agentic AI (Ollama)** — async runs (`POST .../agent-runs` → 202
  `QUEUED`), bounded (≤25 tool calls, ≤25 turns, 300 s), decisions
  validated against discovered schemas, repeated identical failed calls
  aborted, `STALE_REVISION` auto re-read, `validate_layout` + up to 3
  correction rounds, `COMPLETED` / `PARTIALLY_COMPLETED` / `FAILED` /
  `CANCELLED`; persisted run + tool-call rows; cancel (409 when
  terminal); pre-run checkpoint + post-run checkpoint on COMPLETED only;
  Ollama pre-run probe (Ollama-down run → FAILED, 0 tool calls,
  revision untouched). Agent panel with 5 prompt chips, live status,
  expandable tool records, polling + WebSocket updates, honest
  Ollama-down state (verbatim backend error + plain explanation).
- **Real-time events** — STOMP `/ws` (JWT on CONNECT), 14 event types
  (see `docs/websocket-events.md`), after-commit-only publishing,
  Redis Pub/Sub fan-out with per-instance dedup, subscription
  authorization (non-owner SUBSCRIBE → `FORBIDDEN` on
  `/user/queue/errors`, no leak). Angular STOMP client with reconnect,
  heartbeats, dedup, revision-disciplined incremental updates; agent
  panel live over the socket with REST polling fallback.
- **Checkpoints, undo/redo, templates, import/export** — version list +
  restore (append-only, new revision); undo/redo wired in the editor
  through restore (buttons + Ctrl+Z / Ctrl+Shift+Z, stacks seeded from
  `GET .../versions`); three seeded template scenes (living room 10
  objects, office 14, bedroom 9 — all VALID); validated scene import
  (`POST .../import?expectedRevision=`; schema then spatial, 400 naming
  the failed check; cross-scene import normalizes ids); editor Export
  menu: Scene JSON, Import, Screenshot PNG, 3D model GLB.
- **Guards** — one agent run per scene (second create → 409
  `ACTIVE_AGENT_RUN` naming the active run); human mutations, scene/
  project delete blocked with the same 409 while a run is active; reads
  and validation stay unblocked.
- **Research harness** — `benchmarks/run_evaluation.py` (stdlib-only):
  A (direct LLM scene JSON) vs B (MCP agentic) on the 5 prompts, same
  model/catalog/constraints, fixed 17-column CSV + JSON; `dry-run` and
  `stub` modes verified (see §5); `live` PENDING.
- **Docs** — README (rewritten for the final state, with Mermaid
  diagrams and the demo sequence), `docs/architecture.md`,
  `docs/mcp-tools.md`, `docs/scene-schema.md`,
  `docs/websocket-events.md`, `docs/research-evaluation.md`,
  `docs/agent-runs.md`, `docs/api-contracts.md`, this file.

## 2. Partially completed

- **Agent runs with a live model** — the orchestrator, MCP client,
  validation/correction loop, panel, and guards are built and covered by
  stubbed-LLM tests, but **no live-model run has ever happened**: Ollama
  is absent in this VM. Every live run here ends `FAILED` with the clear
  "Ollama is unavailable" error (which is itself verified behavior).
- **Docker Compose** — the file is complete and parses (`docker compose
  config` passes), all four services defined with healthchecks, named
  volumes, loopback-only Postgres/Redis, and the `AGENT_MCP_BASE_URL`
  wiring — but `docker compose up` has never run (Docker blocked in this
  VM). Final verification found the frontend service referenced a
  `frontend/Dockerfile` that did not exist; it is now added (multi-stage
  Node → nginx, `/api` proxied to `backend:8080`) but is itself
  unverified until the Mac build.
- **Research evaluation** — harness built, `dry-run` + `stub` verified;
  the `live` comparison is PENDING (needs Ollama on the Mac). No model
  conclusions exist.
- **Multi-instance fan-out** — designed (per-instance dedup) but never
  exercised with two backend instances; deployment runs a single backend.

## 3. Unimplemented

- Asset file upload (catalog is metadata + procedural builders only).
- "Copy template into my project" (templates open as the demo user's
  scenes; another user reads 404 on the template `sceneId`).
- Render-load stress testing / FPS measurement beyond ~10 objects.
- A DB-level guard for concurrent runs across instances (partial unique
  index on `agent_runs` for active statuses — documented, not built).
- Production hardening: no real secrets management (dev JWT secret in
  `.env.example` is a labelled placeholder), no TLS, no rate limiting,
  no backup story beyond the named Postgres volume. **Do not deploy
  this as-is to the public internet.**

## 4. Architecture decisions

- **Scene state in PostgreSQL JSONB**, not a normalized object table:
  the document is the unit of editing; saves stay atomic and versioning
  is one `scene_versions` row per save. Validation is application-layer
  against the shared JSON Schema (`SceneValidator`) on every mutation.
- **Optimistic revision, not row locking:** the client sends the revision
  it last read; stale writes get 409. Simple, matches the editor flow.
- **MCP integrated, Streamable HTTP:** one process, one auth story; the
  9 tools share `SceneDomainService` with REST. Spring AI 1.0.1 only
  auto-configures SSE, so the server is hand-wired in `McpServerConfig`
  and both MCP auto-configurations are excluded. SDK overridden to
  0.11.0 (Spring AI pins 0.10.0, SSE-only).
- **Ollama on the host, not in Compose:** Apple Silicon GPU acceleration
  only works on the host; Compose points at `host.docker.internal:11434`.
  Ollama fails soft everywhere (chat 503, health `DOWN`, runs FAILED
  with a clear error) — nothing else breaks.
- **Events are notifications, not truth:** Redis carries events only;
  PostgreSQL is the source of truth; reconnects and revision mismatches
  reload via REST. After-commit publishing means rolled-back mutations
  never emit.
- **Agent decisions are inspectable:** the model returns one structured
  JSON-envelope decision per turn (no native Spring AI tool calling), so
  every decision is validated, persisted, and auditable before execution.
- **Undo/redo = version restore:** no extra endpoint; history is
  append-only, addressed by version id, never revision number.
- **Frontend production serving:** multi-stage Node build → nginx, SPA
  fallback for client-side routes, `/api` proxied to the backend service
  (the app calls relative `/api/...`, same as the dev proxy).

## 5. Actual build results

All measured 2026-11-30 on merged main `e7250bd` in the build VM
(4 vCPU shared, ~8 GB RAM; Postgres/Redis local on `::1`).

| Check | Result |
|---|---|
| Backend suite (`cd backend && ./mvnw test`) | **112 tests run, 0 failures, 0 errors, 0 skipped. BUILD SUCCESS. Wall ~2m 12s** (Maven total time 02:12) |
| Frontend suite (`cd frontend && npm test -- --watch=false`) | **160 tests passed, 0 failed, 17 files. Wall ~24s** (Vitest duration 9.81s + startup) |
| Frontend production build (`npm run build`) | **exit 0, no budget warnings. Wall ~17s.** Initial total 440.83 kB raw / 110.08 kB transferred; editor (Three.js) lazy chunk 786.76 kB raw / 163.57 kB |
| `docker compose config` | parses OK (dry — no containers started; see §2) |

## 6. Actual test results — 20-step E2E (final verification)

Run 2026-11-30 against the real stack: backend `:8080` + frontend dev
server `:4200`, real Postgres/Redis, real Chromium (Playwright-core
1.55.0, `--use-gl=angle --use-angle=swiftshader
--enable-unsafe-swiftshader`). Scratch project/scene created for the run
and deleted afterwards (204); demo + template scenes untouched (all
rev 0 after the run).

| # | Step | Result | Evidence |
|---|---|---|---|
| 1 | Start services | **PASS** | health `UP` (postgres/redis/flyway UP, ollama DOWN); frontend HTTP 200 |
| 2 | Register | **PASS** | `POST /auth/register` → 201, token issued |
| 3 | Login | **PASS** | `POST /auth/login` → 200 |
| 4 | Create project (+ scene) | **PASS** | project + scene created, scene rev 0 |
| 5 | Open editor | **PASS** | editor URL loads; hierarchy shows Floor, 4 walls (after room), Sofa, Coffee Table, Television; status bar `Backend: connected · Live: connected · Revision: 4 · Objects: 8` |
| 6 | NL prompt (living room) | **UNVERIFIED** | run `FAILED`, 0 tool calls, "Ollama is unavailable (model qwen2.5:7b…)"; scene rev 4 → 4 (probe blocks checkpoint). **Ollama absent in VM — no live model ran** |
| 7 | MCP discovery/invocation | **PASS** | real Streamable HTTP: `initialize` → `tools/list` = 9 tools incl. `update_lighting`; `get_scene_context` returns the scene. (Note: `/mcp` `tools/call` returns SSE with the stream left open — the client must read the first `data:` frame and close, not read to EOF.) |
| 8 | Real-time events | **PASS** | Plant A added via REST (rev 5) appears in a second tab's hierarchy with no refresh |
| 9 | Progressive construction | **PASS** | room 6×5×2.7 → sofa → coffee table → TV, rev 0→4, 8 objects, `validate` = VALID |
| 10 | Manual transform | **PASS** | properties-panel Position Z −1.5 → 0.5; server confirms sofa at `[-1.5, 0.425, 0.5]`, rev 6 |
| 11 | AI modification (move sofa + dark blue) | **UNVERIFIED** | run `FAILED`, 0 tool calls, "Ollama is unavailable"; sofa unchanged at `[-1.5, 0.425, 0.5]`, rev 6. **Ollama absent** |
| 12 | Deliberate collision | **PASS** | Sofa Two added at the sofa's spot (rev 7); `validate` = INVALID, `COLLISION: Objects 'Sofa' and 'Sofa Two' intersect by 0.850 m`, suggestion `[-1.75, 0.425, -1.8]` |
| 13 | AI correction | **UNVERIFIED** | run `FAILED`, 0 tool calls, "Ollama is unavailable". **Model correction not run.** The correction *mechanism* was verified deterministically in the same step: move Sofa Two to the validator's suggested position → rev 8 (see also `CollisionCorrectionTest`) |
| 14 | Deterministic validation | **PASS** | `POST validate` → VALID, 0 issues |
| 15 | Save | **PASS** | UI Save button: rev 8 → 9 |
| 16 | Refresh | **PASS** | after refresh, hierarchy shows Sofa + Sofa Two, rev 9 |
| 17 | Persistence | **PASS** | REST GET after refresh: 10 objects, rev 9, document identical to pre-refresh |
| 18 | Restart backend | **PASS** | backend stopped (health down), restarted, health UP after ~28s |
| 19 | Persistence after restart | **PASS** | GET after restart: rev 13, 9 objects, document **byte-identical** to pre-restart, `validate` = VALID, 14 `scene_versions` rows |
| 20 | Unauthorized access rejected | **PASS** | other-user GET → 404; unauthenticated GET → 403; other-user PATCH → 404 |

Extra checks in the same run (all PASS): templates open as the demo
user (all 3, rev 0, validate VALID); undo/redo round-trip — delete
(10 → 9 objects, rev 10) → Undo (→ 10, rev 11) → Redo (→ 9, rev 12);
JSON export + validated import — valid import 200 (rev 12 → 13),
schema-invalid file (lighting removed) 400
`"Scene import failed schema validation: $: required property 'lighting'
not found"` with the revision unchanged; PNG download 76,999 bytes;
GLB download 171,900 bytes with `glTF` magic; dashboard lists the
project and scene (rev 13).

**Two honest notes from the run:** (a) an early E2E attempt moved the
sofa into the coffee table and the validator correctly reported the
resulting 0.450 m collision — the import of that document was then
correctly rejected with 400. The script was fixed to move the sofa to
a free spot; the app was right both times. (b) The E2E script itself had
three bugs (object-add body shape, Playwright selector syntax, tab
visibility) — all fixed in the script, none in the app.

## 7. Actual test results — real-browser render check

Playwright Chromium, same stack as §6. Screenshots
`work/screenshots/43`–`54` (43 editor, 44 two-tab sync, 45 manual
transform, 46 validation tab, 47 after refresh, 48 undo/redo, 49 agent
panel, 50 export menu, 51 dashboard, 52 reset camera, 53 focus sofa,
54 hide walls). **Console errors: 0. Page errors: 0. Failed requests: 0**
across the whole run (the deliberate invalid-import 400 was a REST call
from the script, not a browser request — no unexplained 400s in the
browser).

- **Editor:** renders — hierarchy, asset library with thumbnails,
  status bar (`Backend: connected · Live: connected · Revision · Objects
  · Rendering: renderer OK · All changes saved`), Save/Undo/Redo/Export.
- **Dashboard:** renders — Demo Studio card, project card with scene +
  revision, New project / Sign out.
- **Agent panel:** renders — 5 prompt chips, prompt textarea, Send;
  after a run: FAILED badge, "0 tool calls · 357 ms", the prompt quoted,
  the backend's "Ollama is unavailable…" error verbatim plus the plain
  explanation ("Ollama isn't running on this machine — start it with
  `ollama serve` and pull `qwen2.5:7b`, then retry"). No fabricated
  statuses or tool records.
- **Validation tab:** renders — "Run server validation" + live checks
  ("No live issues — empty scene, zero-scale, duplicate names,
  below-ground checks pass."). Server-side VALID was confirmed via REST.
- **Viewport:** the room shell renders; with **Hide walls** the furnished
  room renders correctly — detailed sofa (cushions, arms), coffee table,
  TV, plant on the floor (screenshot 54). **Framing note:** the default /
  reset camera sits outside the walls, so furniture is hidden behind
  them until the user hides walls, orbits, or focuses an object. Same
  framing as the Day 2 verification (screenshot 18) — not a regression,
  but the first thing a new user sees. Focus (F) on the sofa zooms very
  close (camera ends up inside the sofa's bounding volume — screenshot
  53 shows mostly beige fabric + gizmo).

## 8. Actual benchmark results

Only measured numbers; stub numbers are labelled as stub.

- **Scene save latency, live backend** (10-object living room, this VM,
  measured in the research-harness session): full-document PUT median
  **97 ms** [70, 80, 97, 116, 190]; object PATCH median **97 ms**
  [95, 96, 97, 140, 196]; POST validate median **202 ms**
  [115, 202, 289]; POST create-room median **218 ms** [191, 218, 299].
  VM-only numbers — not Sai's Mac.
- **A-vs-B harness, `stub` mode** (verified 2026-11-30 against the live
  backend): 10/10 rows `COMPLETED`, final validation `VALID` on all 10,
  0 collisions / 0 boundary violations / 0 invalid asset refs; stub-A
  504–1,198 ms per prompt, stub-B 788–2,627 ms with 5–13 tool calls.
  Results: `benchmarks/results/eval-stub-verify.csv` (+ `.json`).
  **`model="stub (no live model)"` — harness smoke-test numbers, not
  model results; the stub scenes are valid by construction.**
- **A-vs-B harness, `live` mode: PENDING.** Ollama absent in this VM;
  with Ollama down the harness exits 2 with all rows `PENDING` and no
  numbers. No live-model comparison exists.
- **Load/stress:** no SceneMind load test was run. Render-load beyond
  ~10 objects and frame-time numbers were not measured.

## 9. Known limitations

- All 5 verification prompts UNVERIFIED (no live Ollama model here).
- `docker compose up` never run here; frontend Dockerfile added in
  final verification is unverified until the Mac build.
- Multi-instance Redis fan-out unverified; single-instance guards only.
- Pre-run probe gap (Ollama dying between probe and first model call,
  or a missing model, still bumps the revision via the checkpoint).
- Gizmo Y-drift (cosmetic; validation flags the resulting float).
- `save_scene` description not persisted (by design — no column).
- Default camera framing hides furniture behind walls (see §7).
- MCP GET `/mcp` stream 403 noise (pre-existing, harmless; tools work).
- `THREE.WebGLShadowMap: PCFSoftShadowMap has been removed` console
  warning (Three.js deprecation, harmless).
- Test-suite residue: the backend suite leaves `domain-*@test.local`
  users/projects in the shared dev Postgres (rolled-back tests clean up;
  a few committing tests do not). Cosmetic; the demo account and
  templates are unaffected.
- The dashboard shows a "Demo Studio — Studio Scene" card to every
  signed-in user (via the demo service); opening it as a non-demo user
  was not exercised in this verification.

## 10. Exact startup commands

### Mac — Docker Compose (recommended first run)

```bash
ollama serve
ollama pull qwen2.5:7b
cp .env.example .env          # set JWT_SECRET to a real random value
docker compose -f infrastructure/docker-compose.yml up --build
# Backend http://localhost:8080 · Frontend http://localhost:4200
# Health: curl http://localhost:8080/api/v1/health   (expect ollama: UP)
# Demo: demo@scenemind.local / DemoPass123!
```

Verify on first Compose run: (1) all four containers healthy,
(2) `GET /api/v1/health` shows `ollama: UP`, (3) `GET /api/v1/mcp/tools`
lists 9 tools, (4) the frontend Dockerfile builds (first-time check),
(5) run the 5 verification prompts from the AI Agent panel, (6) run the
research harness:
`python3 benchmarks/run_evaluation.py --mode live --model qwen2.5:7b`.

### Mac / VM — local dev (no Docker)

```bash
# Postgres 16 + Redis 7 running locally (Mac: brew services start postgresql@16 redis)
# Backend
cd backend && ./mvnw spring-boot:run        # http://localhost:8080
# Frontend (another terminal)
cd frontend && npm install && npm start     # http://localhost:4200 (ng serve, /api proxied to :8080)
# Ollama on the host: ollama serve && ollama pull qwen2.5:7b
```

VM note: use `JAVA_HOME=/home/hatch/.local/jdk21` and, after a reboot,
`-Dmaven.repo.local=/home/hatch/.m2/repository`; Postgres/Redis on
`[::1]` (Java TCP to `127.0.0.1` is intercepted in the VM). Docker
containers cannot run in the build VM.

## 11. Recommended next steps

1. **Mac Compose run** (Sai) — the single most important next step:
   `docker compose up --build` with Ollama up; confirm the frontend
   Dockerfile builds and the app serves. Report any build failure back
   with the log.
2. **Run the 5 verification prompts** on the Mac with `qwen2.5:7b` and
   record pass/fail per prompt (layout VALID? correct assets? tool-call
   counts?). If the model ignores the JSON envelope (prose `DONE`), the
   run completes with 0 tool calls — the summary will show it; that is a
   model-behavior finding, not a crash.
3. **Run the A-vs-B live evaluation** —
   `python3 benchmarks/run_evaluation.py --mode live --model qwen2.5:7b`
   — and record the CSV before drawing any conclusion about MCP-vs-direct.
   One model, five prompts, one run each cannot support a general claim;
   repeat with `--model` variants if the comparison matters.
4. **Decide on the model** — `qwen2.5:7b` is provisional until a
   tool-call round-trip is verified; if it underperforms, try a larger
   Qwen or another tool-capable local model and re-run prompts 1–5.
5. **Small fixes worth doing next:** default camera framing (frame the
   room interior on open, or auto-hide walls when the camera is
   outside); Focus (F) distance (stop the camera outside the object's
   bounding volume); gizmo Y-drift; the DB-level guard for concurrent
   runs (partial unique index on `agent_runs` for active statuses);
   clean up test-suite residue users in the dev DB.
6. **Do not** treat the stub harness numbers as model results, do not
   deploy publicly without real secrets/TLS, and do not claim
   production-ready or research-validated until steps 1–3 are done and
   recorded.
