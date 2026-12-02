# Architecture

## Modules

```
scenemind-ai-backend/            (this worktree; target repo https://github.com/Sai5636789/Makeascene — local only until Sai approves a push)
├── backend/                     Spring Boot 3.4.5 app (Java 21, Maven)
│   └── src/main/java/com/scenemind
│       ├── auth/                User entity, BCrypt register/login, JWT (JJWT, 8h TTL)
│       ├── projects/            Project CRUD, owner = authenticated user
│       ├── scenes/              Scene CRUD, JSONB state, revision guard, scene_versions
│       ├── assets/              Asset metadata rows (name/type/url); no upload yet
│       ├── spatial/             Pure geometry helpers (meters, Y-up, radians)
│       ├── agent/               Ollama chat via Spring AI ChatClient (fail-soft 503)
│       ├── mcp/                 Spring AI MCP SyncClient (stdio) + GET /api/v1/mcp/tools
│       ├── realtime/            STOMP /ws, JWT CONNECT auth (handshake only, Day 1)
│       ├── common/              ApiError envelope, @RestControllerAdvice, SceneValidator, health
│       └── configuration/       SecurityConfig (stateless JWT filter), DemoSeeder
├── mcp-server/                  Separate Spring Boot module, MCP server over stdio
│                                Tools: ping, scene.validate (same JSON Schema as backend)
├── infrastructure/              docker-compose.yml (postgres, redis, backend, frontend)
├── shared-contracts/            scene-schema.json / scene-schema.ts (fixed contract)
└── docs/                        architecture.md (this file), scene-schema.md
```

## Data flow

```
Browser (Angular + Three.js)
  │  REST /api/v1/*  (JWT Bearer)          STOMP /ws (JWT on CONNECT)
  ▼                                          ▼
Backend (Spring Boot)
  │  JPA / Flyway                          Simple broker /topic (no events yet)
  ▼
PostgreSQL 16 (JSONB scene state)    Redis 7 (presence/cache; Day 1: health-checked only)
  │
  │  stdio (spawns jar)
  ▼
MCP server (scene.validate, ping)
  │
  │  HTTP (host Ollama, :11434)
  ▼
Ollama — qwen2.5:7b (provisional; NOT present in the build VM)
```

## Key decisions

- **Scene state in PostgreSQL JSONB**, not a normalized object table:
  the scene document is the unit of editing (whole-document save), so
  storing it as one JSONB value keeps saves atomic and versioning trivial
  (one `scene_versions` row per save). Validation happens in the
  application layer against the shared JSON Schema, in both the backend
  (`SceneValidator`) and the MCP server (`scene.validate`).
- **Optimistic revision, not row locking:** the client sends the revision
  it last read; the server rejects stale writes with 409. This matches the
  editor's save flow and is simple to reason about. Revision starts at 0.
- **Stateless JWT auth:** BCrypt passwords, JJWT-signed tokens, 8h TTL,
  no server-side session. The same token authenticates REST and the STOMP
  CONNECT frame (header trimmed before parsing — the SyncSpace lesson).
- **MCP over stdio, separate module:** the MCP server is its own Spring
  Boot jar so it can be spawned by any client, not only this backend. The
  backend's `McpService` creates the SyncClient lazily (on demand), so a
  missing/unbuilt jar returns 503 from `/api/v1/mcp/tools` instead of
  breaking boot.
- **Ollama on the host, not in Compose:** Apple Silicon GPU acceleration
  only works on the host. Compose sets
  `OLLAMA_BASE_URL=http://host.docker.internal:11434`. When Ollama is
  absent, the backend still boots and serves everything except chat.
- **Flyway 11.16.0:** Flyway 10 rejects PostgreSQL 16; 11.16.0 is pinned
  via the `flyway.version` property plus `flyway-database-postgresql`.
- **Spring AI 1.0.0 on Boot 3.4.5:** the 1.0.x line targets Boot 3.4/3.5
  (verified against the Spring AI docs/BOM); Spring AI 2.x requires Boot 4.
- **Demo seeder:** an idempotent `ApplicationRunner` (skipped under the
  `test` profile) seeds the demo account/project/scene so the editor has
  something real to open on first run. It only creates what is absent.

## API summary (Day 1)

- `POST /api/v1/auth/register`, `POST /api/v1/auth/login`, `GET /api/v1/auth/me`
- `GET/POST /api/v1/projects`, `GET/PUT/DELETE /api/v1/projects/{id}`
- `GET/POST /api/v1/projects/{projectId}/scenes`, `GET/PUT/DELETE .../scenes/{sceneId}`
  (PUT body = full scene document; 409 on stale revision; 400 on invalid document)
- `GET/POST /api/v1/projects/{projectId}/assets` (metadata rows only)
- `GET /api/v1/scenes/{id}` — full scene document with revision
  (project-scoped mirror: `GET /api/v1/projects/{projectId}/scenes/{sceneId}`)
- Object APIs (each also mirrored under
  `/api/v1/projects/{projectId}/scenes/{sceneId}/...`, all owner-scoped,
  `expectedRevision` required): `POST /api/v1/scenes/{id}/objects` → 201,
  `PATCH /api/v1/scenes/{id}/objects/{objectId}` (partial merge),
  `DELETE /api/v1/scenes/{id}/objects/{objectId}`, `POST
  /api/v1/scenes/{id}/room` (Floor + 4 walls, optional ceiling),
  `POST /api/v1/scenes/{id}/validate` → `{status, issues[], suggestions[]}`
- `GET /api/v1/assets`, `GET /api/v1/assets/{id}` — seeded 15-asset
  procedural catalog (`?category=` filter); stale revision → structured
  409 `{code: "STALE_REVISION", message, currentRevision}`
- `POST /api/v1/agent/chat` (503 when Ollama is unreachable)
- `GET /api/v1/mcp/tools` (503 when the MCP server jar is missing/unreachable)
- `GET /api/v1/health` — `{status, postgres, redis, flyway, ollama}` (public)
- `GET /actuator/health` — Spring Boot actuator (db/redis)
- `WS /ws` — STOMP, JWT required on CONNECT

Errors use the `ApiError` envelope: `{timestamp, status, error, message, path}`.
