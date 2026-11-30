# PROGRESS — SceneMind AI backend

Target repo: https://github.com/Sai5636789/Makeascene (public, empty;
local-only build — pushes happen on Sai's approval, same gate as SyncSpace).
Branch: `feature/backend-foundation`. No push has been made.

## What works (verified 2026-11-30)

- **Backend boots and serves** (live `spring-boot:run` run, port 8080):
  `GET /api/v1/health` → `{"status":"UP","postgres":"UP","redis":"UP","flyway":"UP","ollama":"DOWN: ..."}`;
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
- **Assets:** POST/GET metadata rows (name/type/url); no file upload yet.
- **Demo seed (live-verified):** first boot created demo user
  `demo@scenemind.local` / `DemoPass123!`, project "Demo Studio", scene
  "Studio Scene" (revision 0) with 7 objects — Floor (plane 10×10),
  Table (box, wood #8b5a2b), Chair Left, Chair Right (boxes), Column
  (cylinder, grey), Decor Sphere (blue, on the table), Roof Cone (orange);
  directional light [5,8,5] with shadows, ambient 0.6, grid visible/20.
  Login as demo, `GET /api/v1/projects` lists Demo Studio, scene GET
  returns all 7 objects. Seeder is idempotent and skipped under `test`.
  (Dev DB was reset to empty after verification so the next boot re-seeds
  cleanly at revision 0.)
- **MCP (genuine):** `mcp-server` jar boots over stdio; manual JSON-RPC
  check returned `tools/list` with `ping` and `scene.validate`;
  `GET /api/v1/mcp/tools` (live, authenticated) lists both tools.
  The client-lists-tools test proves the round-trip.
- **Agent/Ollama fail-soft:** `POST /api/v1/agent/chat` → 503 with a clear
  message while Ollama is unreachable; nothing else breaks.
- **WebSocket:** STOMP `/ws` configured; CONNECT requires a JWT
  (whitespace-trimmed Bearer); unauthenticated CONNECT is rejected.
  No business events yet — handshake only.
- **Compose:** `infrastructure/docker-compose.yml` validated by YAML
  parsing only (see Known issues).

## Tests — 15/15 passing

`cd backend && ./mvnw test` — **Tests run: 15, Failures: 0, Errors: 0,
Skipped: 0. BUILD SUCCESS.**

| Test class | Tests | Covers |
|---|---|---|
| `FlywayMigrationTest` | 1 | All 7 tables exist, Flyway history, `scenes.state` is JSONB |
| `AuthAndProjectTest` | 5 | Register/login, duplicate 409, unauth 403, wrong password 401, cross-owner 404 |
| `SceneApiTest` | 5 | Create/get/save rev 0→1 + version rows, stale 409, invalid 400, sceneId mismatch 400, asset create |
| `HealthEndpointTest` | 2 | Health endpoint (postgres/redis UP, ollama DOWN), actuator health |
| `McpClientListsToolsTest` | 1 | Client lists `scene.validate` + `ping` from the real server jar |
| `OllamaFailSoftTest` | 1 | Chat → 503 while Ollama is unreachable |

## Bugs found and fixed during verification

1. **JSONB mapping:** Hibernate sent `state` as `varchar` → Postgres
   rejected it (`column "state" is of type jsonb but expression is of type
   character varying`), which broke the first live boot (seeder). Fixed with
   `@JdbcTypeCode(SqlTypes.JSON)` on `Scene.state` and `SceneVersion.state`.
   The test suite had masked it (unflushed inserts in the transactional
   tests); the scene test now flushes before its JDBC count query.
2. **MCP stdio log pollution:** the MCP server logged to stdout, corrupting
   the JSON-RPC stream, so the client timed out. Fixed with
   `logback-spring.xml` sending all server logging to stderr.
3. **MCP client timeout:** server boot takes ~11 s; client timeout raised
   15 s → 30 s.
4. **Build VM quirk:** the system JDK's truststore symlink is broken after
   VM resets (`/etc/ssl/certs/java/cacerts` missing), so Maven must run
   with `JAVA_HOME=/home/hatch/.local/jdk21` (Temurin). Documented in
   AGENTS.md.

## Known issues / not yet verified

- **Ollama BLOCKED in this VM:** no `ollama` binary; `curl` to
  `localhost:11434` fails (connection refused, exit 7 — nothing listening).
  No model downloaded, none attempted. Client is implemented
  (`OllamaChatModel`, base URL from `OLLAMA_BASE_URL`, model
  `qwen2.5:7b` — **provisional** until a tool-call round-trip is verified
  on Sai's Mac). Health reports `ollama: DOWN` with the reason; chat
  returns 503. To verify on the Mac: `ollama serve`, `ollama pull
  qwen2.5:7b`, then health should show `ollama: UP` and chat should reply.
- **Docker Compose NOT run here:** Docker is blocked in the build VM
  (`setns: operation not permitted`). Compose file validated by YAML
  parsing only. Live run happens on Sai's Mac (Ollama on the host, not in
  Compose; MCP jar must be built first — see README).
- Agent runs / tool calls: tables exist; no endpoints yet (next phase).
  Assets: no file upload yet. WebSocket: no business events yet.

## Commits (branch `feature/backend-foundation`)

- `backend-foundation: Spring Boot scaffold, security baseline, health endpoints`
- `scenes: project and scene CRUD with JSONB state and revision guard`
- `mcp: MCP server with scene.validate tool and client tool listing`
- (plus fix commits below)
