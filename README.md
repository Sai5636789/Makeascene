# SceneMind AI


MCP-powered agentic AI platform for interactive 3D scene generation, spatial
reasoning, and real-time editing. Describe a room in plain language and the
agent builds it — tool call by tool call, validated against real geometry —
while a second tab watches the scene change live. Or build it by hand in the
Three.js editor: drag furniture, run the deterministic validator, undo,
export, and come back tomorrow to the same scene.

**Stack:** Angular 22 + Three.js · Java 21 · Spring Boot 3.4.5 · Spring AI
1.0.1 · PostgreSQL 16 (JSONB) · Redis 7 · Flyway 11.16.0 · Ollama (host) ·
genuine MCP server + client over Streamable HTTP · Docker Compose. No AWS,
no paid APIs, no cloud infrastructure.

## What it does

- **Interactive 3D editor** — Three.js viewport with gizmo transforms,
  hierarchy, a 15-asset procedural library with real rendered thumbnails,
  room builder (floor + four walls, optional ceiling), property editing
  with drag-end persistence, and a deterministic spatial validator
  (collisions, out-of-bounds, floating objects) with suggested fixes.
- **Agentic AI (Ollama, local)** — a prompt becomes an async agent run:
  the model drives 9 genuine MCP tools through the backend's own `/mcp`
  endpoint, the orchestrator validates every decision against the
  discovered tool schemas, `validate_layout` checks the result, and up to
  3 correction rounds fix collisions. Runs are persisted (`agent_runs` +
  `agent_tool_calls`), cancellable, and guarded: one run per scene, human
  edits blocked with `409 ACTIVE_AGENT_RUN` while a run is active.
- **Real-time collaboration** — STOMP over `/ws` with Redis Pub/Sub fan-out:
  14 event types (object, scene, agent, tool, validation, checkpoint).
  Two tabs editing the same scene sync live with no refresh; reconnects
  recover from REST; events are after-commit only, so a rolled-back
  mutation never emits.
- **Checkpoints, undo/redo, templates, import/export** — every mutation
  writes a `scene_versions` row; undo/redo restore versions through the
  API; three seeded template scenes (living room, office, bedroom);
  validated scene import (JSON schema + spatial checks, `400` naming the
  failed check); JSON export, PNG screenshot, and GLB (glTF binary) export.

## Architecture

```mermaid
flowchart TB
    Browser["Browser — Angular + Three.js<br/>editor · dashboard · agent panel"]
    Backend["Backend — Spring Boot 3.4.5<br/>REST /api/v1/* · STOMP /ws · MCP /mcp"]
    PG[("PostgreSQL 16<br/>JSONB scene state<br/>scene_versions · agent_runs")]
    Redis[("Redis 7<br/>Pub/Sub scenemind:events:*<br/>per-instance dedup")]
    Ollama["Ollama (host, :11434)<br/>qwen2.5:7b — provisional"]
    Browser -->|"REST (JWT) · STOMP (JWT on CONNECT)"| Backend
    Backend -->|"JPA / Flyway"| PG
    Backend -->|"publish → channel → listener → STOMP"| Redis
    Backend -->|"Spring AI chat · fails soft (503)"| Ollama
    Backend -->|"MCP client (Streamable HTTP, JWT)"| Backend
```

Scene state lives in PostgreSQL as one JSONB document per scene; every
mutation is one transaction (apply → revision bump → `scene_versions` row
→ after-commit event). The MCP server is integrated in the backend and its
9 tools call the same `SceneDomainService` the REST controllers use, so
agent edits obey the same revision guard, ownership checks, and spatial
validation as human edits. Redis carries events only — PostgreSQL stays
the source of truth, and a Redis outage never fails a committed mutation.

```mermaid
sequenceDiagram
    actor User
    User->>Backend: POST /api/v1/scenes/{id}/agent-runs {"prompt": "..."}
    Backend-->>User: 202 QUEUED (run id)
    Backend->>Backend: Pre-run Ollama probe (GET /api/tags, 2s/3s)
    Note over Backend: Ollama down → FAILED, 0 tool calls,<br/>revision untouched (no checkpoint)
    Backend->>Backend: Pre-run checkpoint (scene_versions row + revision bump)
    Backend->>Backend: MCP client discovers 9 tools (tools/list)
    loop bounded: ≤25 tool calls, ≤25 turns, 300s
        Backend->>Ollama: one structured decision (CALL_TOOL | DONE)
        Backend->>Backend: validate decision vs discovered schema
        Backend->>Backend: execute via MCP client, persist AgentToolCall
        Backend->>Backend: STALE_REVISION → auto get_scene_context re-read
    end
    Backend->>Backend: validate_layout (VALIDATING)
    alt VALID
        Backend->>Backend: COMPLETED (+ post-run checkpoint)
    else issues remain after ≤3 correction rounds
        Backend->>Backend: PARTIALLY_COMPLETED (issues listed)
    end
    Backend-->>User: AGENT_* / TOOL_* events over STOMP + REST polling
```

```mermaid
flowchart LR
    Mutation["Scene mutation<br/>(REST or MCP tool)"] --> Tx["DB transaction<br/>commit"]
    Tx -->|"afterCommit only"| Pub["SceneEventPublisher"]
    Pub -->|"scenemind:events:{projectId}"| Redis2[("Redis Pub/Sub")]
    Redis2 --> Listener["Listener (per instance)<br/>dedup by eventId"]
    Listener -->|"STOMP /topic/projects/{id}/*"| Tabs["Connected tabs<br/>incremental apply at rev+1"]
    Tabs -.->|"revision mismatch / reconnect"| REST["GET /api/v1/scenes/{id}<br/>(authoritative reload)"]
```

## Quick start — Sai's Mac (Docker Compose)

Prerequisites: Docker Desktop, Ollama on the host.

```bash
# 1. Ollama on the host (NOT in Compose — Apple Silicon acceleration)
ollama serve
ollama pull qwen2.5:7b        # provisional model choice; see "Ollama" below

# 2. Start everything
cp .env.example .env          # set a real JWT_SECRET at least
docker compose -f infrastructure/docker-compose.yml up --build
```

- Backend: http://localhost:8080 — health: `GET /api/v1/health`
- Frontend: http://localhost:4200
- Postgres: localhost:5432, Redis: localhost:6379 (both bound to
  `127.0.0.1` in Compose — reachable from the host, never exposed on the
  LAN; only the backend and frontend ports are published beyond the host)

**Demo account** (seeded automatically on first backend start):
`demo@scenemind.local` / `DemoPass123!` — opens the "Demo Studio" project
with the "Studio Scene" (a small studio room built from 7 procedural
primitives) plus a "Templates" project holding the three template scenes.
Disable seeding with `DEMO_SEED_ENABLED=false`.

> **Compose status (2026-11-30):** `docker compose up` has **not** been
> run yet — Docker is blocked in the build VM (`setns: operation not
> permitted`), so the file was validated by YAML parsing plus
> `docker compose config` only. The live run happens on Sai's Mac.
> Final verification found and fixed one blocker: the Compose file
> already referenced a `frontend/Dockerfile` that did not exist; it is
> now added (`frontend/Dockerfile` + `frontend/nginx.conf`, multi-stage
> Node build → nginx, `/api` proxied to `backend:8080`) but is itself
> **unverified until the Mac build runs**.

## Local development (no Docker)

Prerequisites: Java 21, Node 22, PostgreSQL 16 + Redis 7 running locally.

```bash
# Backend (http://localhost:8080)
cd backend && ./mvnw test            # full suite, real local Postgres
./mvnw spring-boot:run

# Frontend (http://localhost:4200, /api proxied to :8080)
cd frontend && npm install
npm test -- --watch=false            # Vitest suite
npm run build                        # production build (dist/scenemind)

# MCP verification client (10-step sequence over real Streamable HTTP)
cd backend && ./mvnw -Dtest=McpVerificationClientTest test

# A-vs-B research harness (needs backend; live mode needs Ollama too)
python3 benchmarks/run_evaluation.py --mode stub --base-url http://[::1]:8080
```

Config is env-driven with dev defaults (`backend/src/main/resources/application.yml`):
`SPRING_DATASOURCE_URL` (default `jdbc:postgresql://[::1]:5432/scenemind?sslmode=disable`),
`SPRING_DATASOURCE_USERNAME/PASSWORD` (default `scenemind`/`scenemind`),
`SPRING_REDIS_HOST` (default `::1`), `JWT_SECRET`, `OLLAMA_BASE_URL`
(default `http://localhost:11434`), `OLLAMA_MODEL` (default `qwen2.5:7b`),
`MCP_SERVER_NAME/VERSION/ENDPOINT`, `AGENT_MAX_TOOL_CALLS/MAX_ITERATIONS/
RUN_TIMEOUT/MCP_BASE_URL/MAX_VALIDATION_ROUNDS`, `DEMO_SEED_ENABLED`.
See `.env.example` for all vars. `.env.example` holds dev placeholders
only (local `scenemind`/`scenemind` DB credentials, a `dev-only-secret-
change-me` JWT secret, the public demo password) — no real credentials.

## API

Auth: `POST /api/v1/auth/register`, `POST /api/v1/auth/login` (BCrypt +
JWT, 8h TTL), `GET /api/v1/auth/me`. Errors use the `ApiError` envelope
`{timestamp, status, error, message, path}`; stale revisions and the
active-run guard use structured bodies (`STALE_REVISION`,
`ACTIVE_AGENT_RUN` — see `docs/api-contracts.md`). All scene routes are
owner-scoped through the project: cross-owner access reads as **404**.

- Projects: `GET/POST /api/v1/projects`, `GET/PUT/DELETE /api/v1/projects/{id}`
- Scenes: `GET/POST /api/v1/projects/{projectId}/scenes`,
  `GET /api/v1/scenes/{id}`, `PUT /api/v1/projects/{projectId}/scenes/{sceneId}`
  (full document; revision starts at 0, +1 per save, stale → 409),
  `DELETE` — scene/project delete is rejected with `409 ACTIVE_AGENT_RUN`
  while an agent run is active on the scene (cancel first)
- Objects (each also mirrored under
  `/api/v1/projects/{projectId}/scenes/{sceneId}/...`, all owner-scoped,
  `expectedRevision` required): `POST /api/v1/scenes/{id}/objects` → 201
  (body `{expectedRevision, object}`), `PATCH .../objects/{objectId}`,
  `DELETE .../objects/{objectId}`, `POST .../room` (Floor + 4 walls,
  optional ceiling), `POST .../validate` →
  `{status: VALID|WARNING|INVALID, issues[], suggestions[]}`
- Assets: `GET /api/v1/assets` (`?category=` filter),
  `GET /api/v1/assets/{id}` — the seeded 15-asset procedural catalog
- Templates: `GET /api/v1/templates` — the three built-in template scenes
  in definition order; open one with `GET /api/v1/scenes/{sceneId}` and
  edit it like any scene (demo user owns them; another user reads 404)
- Scene import: `POST /api/v1/scenes/{sceneId}/import?expectedRevision={n}`
  — body is a complete scene document; validated against the JSON schema
  then the spatial validator, rejected with 400 naming the failed check;
  `expectedRevision` is a query parameter because the body IS the
  document (see `docs/api-contracts.md`)
- Versions (checkpoints): `GET /api/v1/scenes/{id}/versions` (newest
  first, metadata only), `POST .../versions/{versionId}/restore`
  (requires current `expectedRevision`; restores as a **new** revision,
  history append-only; broadcasts `VERSION_RESTORED`). Undo/redo in the
  editor is built entirely on restore — no extra endpoint.
- Agent: `POST /api/v1/agent/chat` — 503 while Ollama is unreachable;
  agent runs: `POST /api/v1/scenes/{sceneId}/agent-runs` (202, async;
  409 `ACTIVE_AGENT_RUN` while another run on the scene is active),
  `GET /api/v1/agent-runs/{runId}`, `POST .../cancel` (409 when
  terminal), `GET .../tools`, `GET /api/v1/scenes/{sceneId}/agent-runs`
  (see `docs/agent-runs.md`)
- MCP: `POST/GET/DELETE /mcp` — Streamable HTTP endpoint serving the 9
  scene tools (`get_scene_context`, `search_assets`, `create_room`,
  `add_object`, `update_object`, `remove_object`, `validate_layout`,
  `save_scene`, `update_lighting`), JWT required;
  `GET /api/v1/mcp/tools` lists the same 9 from the server's live tool
  registry (see `docs/mcp-tools.md`)
- Health: `GET /api/v1/health`
  (`{status, postgres, redis, flyway, ollama}`), `GET /actuator/health`
- WebSocket: STOMP `/ws`, JWT required on CONNECT; 14 event types on
  `/topic/projects/{id}/scene-events|agent-events|validation-events`
  (see `docs/websocket-events.md`)

Scene contract: `shared-contracts/scene-schema.json`, documented in
`docs/scene-schema.md`; architecture in `docs/architecture.md`.

## The 5 verification prompts

The agent panel ships the five prompts as clickable chips; each is an
end-to-end check of the agentic path:

1. Create a 6×5 m living room with a sofa, coffee table, TV, two plants
   and warm lighting
2. Create an office with 4 desks, 4 chairs and a bookshelf
3. Move the sofa closer to the TV and make it dark blue
4. Find the overlapping furniture and correct the layout
5. Add two floor lamps near the sofa

**Status: all 5 UNVERIFIED against a live model** (2026-11-30). Ollama is
absent in the build VM (no binary, nothing on `:11434`), so no model has
ever run here; the collision-correction *mechanism* behind prompt 4 is
verified without a model (`CollisionCorrectionTest`: INVALID → suggested
position → move → VALID), but the model's *use* of it is not. To verify
on the Mac: `ollama serve`, `ollama pull qwen2.5:7b`, health should show
`ollama: UP`, then run each prompt from the AI Agent panel. The A-vs-B
research harness (`benchmarks/run_evaluation.py`, `docs/research-evaluation.md`)
runs the same five prompts as a measured comparison once Ollama exists;
its `live` execution is PENDING and its `stub`/`dry-run` numbers are
harness smoke-test numbers, not model results.

## Demo sequence (5 parts — run on the Mac with Ollama up)

1. **Living room creation** — from the AI Agent panel, send prompt 1.
   Expect: a 6×5 m room, sofa, coffee table, TV, two plants, warm
   lighting (ambient `#ffd9a0` at 0.9, directional `#fff2dd`), final
   validation VALID.
2. **Sofa move + dark blue** — send prompt 3. Expect: the sofa moves
   closer to the TV and turns dark blue; layout stays VALID.
3. **Manual collision + AI fix** — drag a second sofa onto the first (or
   add one at the same spot), confirm the Validation tab reports INVALID
   with a collision, then send prompt 4. Expect: the agent moves the
   overlapping piece to a free position and validation returns VALID.
4. **Save + refresh persistence** — Save, refresh the browser, confirm
   the same objects, positions, and revision are still there.
5. **Second-tab live sync** — open the same scene in a second tab, add
   an object in one tab, watch it appear in the other with no refresh.

Honest note: parts 1–3 need Ollama running on the Mac; in this VM they
fail fast with the clear "Ollama is unavailable" error and leave the
scene untouched. Parts 4–5 are verified in this VM (see
`docs/DELIVERY.md`).

## Verified results (final verification, 2026-11-30, merged main)

Full detail: `docs/DELIVERY.md`, `PROGRESS.md`.

| Check | Result |
|---|---|
| Backend suite (`./mvnw test`) | **112 tests, 0 failures, 0 errors, ~2m 12s** |
| Frontend suite (`npm test -- --watch=false`) | **160 tests, 0 failures, 17 files, ~24s** |
| Frontend production build (`npm run build`) | exit 0, no budget warnings, ~17s |
| 20-step E2E (real backend + frontend + Postgres/Redis + Chromium) | 17 PASS, 3 UNVERIFIED (steps 6/11/13 — Ollama absent), 0 FAIL |
| MCP over the real protocol | 9 tools discovered; context → room → add → validate → save |
| Two-tab live sync | Plant added in one tab appears in the other, no refresh |
| Templates (demo user) | all 3 open, rev 0, validate VALID |
| Undo/redo | delete → undo → redo round-trip via version restore |
| JSON export + validated import | valid import 200 (rev +1); schema-invalid file 400, nothing written |
| PNG + GLB download | PNG 76,999 bytes; GLB 171,900 bytes, `glTF` magic |
| Restart persistence | scene byte-identical after backend restart (rev 13, 9 objects, VALID) |
| Unauthorized access | other-user GET/PATCH → 404; unauthenticated GET → 403 |
| Real-browser render (Chromium, SwiftShader) | editor, dashboard, templates, agent panel, validation tab render; **0 console errors, 0 page errors, 0 failed requests** |

## Known issues / not yet verified

- `docker compose up` was **not** run here — Docker is blocked in the build
  VM. The compose file was validated by YAML parsing + `docker compose
  config` only; the live run happens on Sai's Mac. The missing frontend
  Dockerfile found in final verification is now added but is itself
  unverified until that Mac build.
- Ollama connectivity/model — unverified until the Mac run (see above);
  all 5 verification prompts UNVERIFIED; the A-vs-B `live` evaluation is
  PENDING.
- Multi-instance Redis fan-out is unverified (single backend in
  deployment; per-instance dedup is designed for it but no two-instance
  run has happened). Render-load stress beyond ~10 objects / frame-time
  numbers were not measured (headless SwiftShader timings would not
  represent the Mac anyway).
- Concurrent-run and delete guards are single-instance checks (per-scene
  lock + committed-row check); across two backend instances they are
  best-effort — no DB-level guard (a partial unique index on `agent_runs`
  for active statuses would close it).
- Pre-run Ollama probe gap: Ollama failing between the probe and the
  first model call, or Ollama up with the model missing, still bumps the
  revision via the pre-run checkpoint.
- Gizmo Y-drift (not fixed): gizmo drags perturb Y slightly (e.g. sofa
  0.425 → 0.672 on an X drag) — cosmetic; validation correctly flags the
  resulting float.
- `save_scene` description is validated, returned, and logged, but not
  persisted — `scene_versions` has no description column by design.
- Default camera framing: on opening a room the camera sits outside the
  walls, so furniture is hidden until the user hides walls, orbits, or
  focuses an object. Same framing as the Day 2 verification; the
  furniture itself renders correctly (verified with Hide walls).
- The MCP client's long-lived GET `/mcp` stream requests are denied by
  Spring Security (pre-existing Day 2 noise, 32 occurrences in one
  verification run); POST tool calls work — the noise is unchanged.
- Harmless console warning: `THREE.WebGLShadowMap: PCFSoftShadowMap has
  been removed. Using PCFShadowMap instead.` (Three.js deprecation.)
