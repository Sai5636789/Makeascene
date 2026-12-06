# SceneMind AI — Backend


MCP-powered agentic AI platform for interactive 3D scene generation, spatial
reasoning, and real-time editing. This worktree holds the Java backend (with
the integrated MCP server), infrastructure, and docs. (The Angular frontend
lives in a separate worktree and is owned by another worker.)

**Stack:** Java 21 · Spring Boot 3.4.5 · Spring AI 1.0.1 · PostgreSQL 16
(JSONB) · Redis 7 · Flyway 11.16.0 · Ollama (host) · MCP over Streamable HTTP
at `/mcp` (integrated in the backend).

## Quick start — Sai's Mac (Docker Compose)

Prerequisites: Docker Desktop, Ollama on the host.

```bash
# 1. Ollama on the host (NOT in Compose — Apple Silicon acceleration)
ollama serve
ollama pull qwen2.5:7b        # provisional model choice; see "Ollama" below

# 2. Start everything
cp .env.example .env          # adjust JWT_SECRET at least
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
primitives). Disable seeding with `DEMO_SEED_ENABLED=false`.

## Local development (no Docker)

Prerequisites: Java 21, Maven (wrapper included), PostgreSQL 16 + Redis 7
running locally.

```bash
# Backend
cd backend && ./mvnw test            # full test suite (real local Postgres)
./mvnw spring-boot:run               # http://localhost:8080

# MCP verification client (10-step sequence over real Streamable HTTP)
./mvnw -Dtest=McpVerificationClientTest test
```

Config is env-driven with dev defaults (`backend/src/main/resources/application.yml`):
`SPRING_DATASOURCE_URL` (default `jdbc:postgresql://[::1]:5432/scenemind?sslmode=disable`),
`SPRING_DATASOURCE_USERNAME/PASSWORD` (default `scenemind`/`scenemind`),
`SPRING_REDIS_HOST` (default `::1`), `JWT_SECRET`, `OLLAMA_BASE_URL`
(default `http://localhost:11434`), `OLLAMA_MODEL` (default `qwen2.5:7b`),
`MCP_SERVER_NAME/VERSION/ENDPOINT`, `AGENT_MAX_TOOL_CALLS/MAX_ITERATIONS/
RUN_TIMEOUT/MCP_BASE_URL/MAX_VALIDATION_ROUNDS`, `DEMO_SEED_ENABLED`.
See `.env.example` for all vars.

## API (Day 1)

- Auth: `POST /api/v1/auth/register`, `POST /api/v1/auth/login` (BCrypt + JWT, 8h TTL), `GET /api/v1/auth/me`
- Projects: `GET/POST /api/v1/projects`, `GET/PUT/DELETE /api/v1/projects/{id}` (owner only)
- Scenes: `GET/POST /api/v1/projects/{projectId}/scenes`, `GET/PUT/DELETE .../scenes/{sceneId}` — PUT takes the full scene document; revision starts at 0, +1 per save, stale revision → 409, invalid document → 400
- Assets: `GET/POST /api/v1/projects/{projectId}/assets` (metadata rows only; no file upload yet)
- Templates: `GET /api/v1/templates` — the three built-in template scenes (living room, office, bedroom) in the demo user's "Templates" project; open one with `GET /api/v1/scenes/{sceneId}` and edit it like any scene
- Scene import: `POST /api/v1/scenes/{sceneId}/import?expectedRevision={n}` — body is a complete scene document (same schema as an export); validated against the JSON schema and the spatial validator, rejected with 400 naming the failed check; `expectedRevision` is a query parameter because the body is the document itself (see `docs/api-contracts.md`)
- Agent: `POST /api/v1/agent/chat` — 503 while Ollama is unreachable;
  agent runs: `POST /api/v1/scenes/{sceneId}/agent-runs` (202, async),
  `GET /api/v1/agent-runs/{runId}`, `POST .../cancel`,
  `GET .../tools`, `GET /api/v1/scenes/{sceneId}/agent-runs`
  (see `docs/agent-runs.md`)
- MCP: `POST/GET/DELETE /mcp` — Streamable HTTP endpoint serving the 9 scene tools (`get_scene_context`, `search_assets`, `create_room`, `add_object`, `update_object`, `remove_object`, `validate_layout`, `save_scene`, `update_lighting`), JWT required; `GET /api/v1/mcp/tools` lists the same 9 from the server's live tool registry (see `docs/mcp-tools.md`)
- Health: `GET /api/v1/health` (`{status, postgres, redis, flyway, ollama}`), `GET /actuator/health`
- WebSocket: STOMP `/ws`, JWT required on CONNECT (`Authorization: Bearer <token>`)

Errors use the `ApiError` envelope: `{timestamp, status, error, message, path}`.
Scene contract: `shared-contracts/scene-schema.json`, documented in
`docs/scene-schema.md`; architecture in `docs/architecture.md`.

## Ollama — current status: BLOCKED in the build VM (documented, not hidden)

- **Evidence (2026-11-30):** no `ollama` binary in the VM; `curl` to
  `localhost:11434` returns exit code 7 (connection refused, nothing
  listening on port 11434). No model was downloaded and none was attempted.
- The backend implements the Ollama chat client (Spring AI
  `OllamaChatModel`, base URL from `OLLAMA_BASE_URL`) so it **fails soft**:
  chat returns a clear 503, health reports `ollama: DOWN` with the reason,
  and everything else works. This is verified by tests
  (`OllamaFailSoftTest`, `HealthEndpointTest`).
- **Model choice (provisional): `qwen2.5:7b`** — lightweight, good tool
  selection. Provisional until a tool-call round-trip is verified on Sai's
  Mac with Ollama installed (`ollama serve` + `ollama pull qwen2.5:7b`).
- **To verify on the Mac:** start Ollama, then `GET /api/v1/health`
  should show `ollama: UP`, and `POST /api/v1/agent/chat` should return a
  real reply instead of 503.

## Known issues / not yet verified

- `docker compose up` was **not** run here — Docker is blocked in the build
  VM (`setns: operation not permitted`). The compose file was validated by
  YAML parsing only; the live run happens on Sai's Mac.
- Ollama connectivity/model (see above) — unverified until the Mac run.
- Agent runs / tool calls: async orchestrator + genuine MCP client
  implemented (see `docs/agent-runs.md`); no live-model round-trip has
  run in this VM yet — Ollama is absent, so model behavior is covered
  by stubbed-LLM tests only. Assets have no file upload yet.
- WebSocket: connection handshake with JWT auth only; no business events yet.
